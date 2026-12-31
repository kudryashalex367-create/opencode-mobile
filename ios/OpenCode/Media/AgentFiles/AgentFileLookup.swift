import Foundation

/// Bounded, deterministic fallback resolution for relative file references
/// when a direct read from the session root returns 404 (`#67892`, `#248`).
nonisolated enum AgentFileLookup {
  static func normalizedRelative(_ path: String) -> String {
    var result = path.replacingOccurrences(of: "\\", with: "/")
    while result.hasPrefix("./") {
      result.removeFirst(2)
    }
    return result
  }

  /// Marks a candidate list that overflowed its metadata budget: a dropped
  /// path may collide with the one being looked for, so resolution stays
  /// indeterminate rather than guessing.
  static let truncatedCandidate = "\u{0}truncated-path-hints"

  /// Extracts candidate file paths and shell working directories (prefixed
  /// with `"dir:"`) from the session's loaded transcript items, newest first.
  /// `home` expands `~/` candidates when the session folder doesn't imply one;
  /// otherwise those stay `~/` for lookup to expand with the server's home.
  static func transcriptCandidates(
    from items: [OpenCodeTranscriptItem],
    directory: String?,
    home: String? = nil
  ) -> [String] {
    var seen: Set<String> = []
    var result: [String] = []
    let resolvedHome = home ?? AgentFileReference.home(from: directory)
    func recordTruncated() {
      if seen.insert(truncatedCandidate).inserted { result.append(truncatedCandidate) }
    }

    func record(_ raw: String, isDirectory: Bool = false) {
      let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
      guard !trimmed.isEmpty, !trimmed.contains("*") else { return }
      let clean = isDirectory ? trimmed : (AgentFileReference.withLocation(trimmed)?.path ?? trimmed)
      let ref = AgentFileReference(path: clean)
      guard !clean.hasPrefix("~") || ref.isTildePath else { return }
      let resolved = ref.target(in: directory, home: resolvedHome)?.absolutePath
      guard let normalized = resolved ?? (ref.isTildePath ? clean : nil) else { return }
      let entry = isDirectory ? "dir:" + normalized : normalized
      let dedupKey = AgentFileReference.isWindowsAbsolute(normalized) ? entry.lowercased() : entry
      if seen.insert(dedupKey).inserted {
        result.append(entry)
      }
    }

    for item in items.reversed() {
      switch item {
      case let .tool(_, call):
        if let object = call.input.object {
          if call.name.lowercased() == "shell" || call.name.lowercased() == "bash" {
            for key in ["workdir", "cwd", "directory"] {
              if let dir = object[key]?.string { record(dir, isDirectory: true) }
            }
          } else {
            for key in ["filePath", "path", "file_path"] {
              if let file = object[key]?.string { record(file) }
            }
          }
        }
        if let script = call.scriptCalls {
          for nested in script.calls {
            if nested.filesTruncated || nested.foldersTruncated { recordTruncated() }
            for folder in nested.folders { record(folder, isDirectory: true) }
            for file in nested.files { record(file) }
          }
        }
      case let .userFiles(_, files):
        for file in files {
          if let path = file.path { record(path) }
        }
      default:
        break
      }
    }
    return result
  }

  /// Whether any candidate is a `~/` path that lookup needs the server's
  /// home folder to expand.
  static func hasTildeCandidate(_ candidates: [String]) -> Bool {
    candidates.contains { entry in
      let path = entry.hasPrefix("dir:") ? entry.dropFirst(4) : entry[...]
      return path.hasPrefix("~")
    }
  }

  /// What transcript tool paths say about a relative file reference.
  enum ToolTargetResolution: Equatable, Sendable {
    /// No candidate names it.
    case none
    /// Candidate targets in try order (exact paths before working directories).
    case matched([AgentFileReference.Target])
    /// Several distinct candidates name different files: never guess.
    case ambiguous
    /// A candidate couldn't be resolved (an unknown server home) or the hint
    /// list overflowed: nothing can safely be concluded.
    case indeterminate
  }

  /// Matches `reference` against transcript tool paths and shell working
  /// directories. Exact file paths come before working-directory guesses, and
  /// repeated distinct candidates are ambiguous rather than guessed.
  static func toolTargetResolution(
    for reference: AgentFileReference,
    in directory: String?,
    home: String? = nil,
    candidates: [String],
    excluding triedAbsolutePath: String?,
    excludingAlso extraTriedPaths: [String] = [],
    maxCount: Int = 2
  ) -> ToolTargetResolution {
    guard reference.isRelativeForFallback, maxCount > 0 else { return .none }
    let rel = normalizedRelative(reference.path)
    guard !rel.isEmpty else { return .none }
    let isWindows = directory.map(AgentFileReference.isWindowsAbsolute) == true
    let suffix = "/" + (isWindows ? rel.lowercased() : rel)
    var excluded: Set<String> = []
    for path in [triedAbsolutePath].compactMap({ $0 }) + extraTriedPaths {
      excluded.insert(isWindows ? path.lowercased() : path)
    }

    var exact: [AgentFileReference.Target] = []
    var exactKeys: Set<String> = []
    var folders: [AgentFileReference.Target] = []
    var folderKeys: Set<String> = []
    var indeterminate = false

    for entry in candidates {
      if entry == truncatedCandidate {
        indeterminate = true
        continue
      }
      let candidatePath: String
      let isDirectory: Bool
      if entry.hasPrefix("dir:") {
        let dir = String(entry.dropFirst(4))
        candidatePath = dir.hasSuffix("/") ? dir + rel : dir + "/" + rel
        isDirectory = true
      } else {
        let comparable = isWindows ? entry.lowercased() : entry
        guard comparable.hasSuffix(suffix) else { continue }
        candidatePath = entry
        isDirectory = false
      }
      let candidateRef = AgentFileReference(path: candidatePath, line: reference.line)
      guard let target = candidateRef.target(in: directory, home: home) else {
        if candidateRef.isTildePath { indeterminate = true }
        continue
      }
      let key = isWindows ? target.absolutePath.lowercased() : target.absolutePath
      guard !excluded.contains(key) else { continue }
      if isDirectory {
        if folderKeys.insert(key).inserted { folders.append(target) }
      } else if exactKeys.insert(key).inserted {
        exact.append(target)
      }
    }

    if indeterminate { return .indeterminate }
    // Two distinct exact paths (even one in-session and one outside) name
    // different files: don't guess between them, and don't fall through to a
    // working-directory guess or a search either.
    if exact.count > 1 { return .ambiguous }
    let exactKeysSet = Set(exact.map { isWindows ? $0.absolutePath.lowercased() : $0.absolutePath })
    let uniqueFolders = folders.filter {
      let key = isWindows ? $0.absolutePath.lowercased() : $0.absolutePath
      return !exactKeysSet.contains(key)
    }
    // Likewise repeated working-directory guesses: only a single one may win.
    if exact.isEmpty, uniqueFolders.count > 1 { return .ambiguous }
    let targets = Array((exact + (uniqueFolders.count > 1 ? [] : uniqueFolders)).prefix(maxCount))
    return targets.isEmpty ? .none : .matched(targets)
  }

  /// Up to `maxCount` candidate targets matching `reference` from transcript
  /// tool paths and shell working directories. Exact file paths come before
  /// working-directory guesses; ambiguous candidates yield none.
  static func matchingToolTargets(
    for reference: AgentFileReference,
    in directory: String?,
    home: String? = nil,
    candidates: [String],
    excluding triedAbsolutePath: String?,
    excludingAlso extraTriedPaths: [String] = [],
    maxCount: Int = 2
  ) -> [AgentFileReference.Target] {
    guard case let .matched(targets) = toolTargetResolution(
      for: reference, in: directory, home: home, candidates: candidates,
      excluding: triedAbsolutePath, excludingAlso: extraTriedPaths, maxCount: maxCount
    ) else { return [] }
    return targets
  }

  /// Resolves a `GET /api/fs/find` response only when exactly one file
  /// unambiguously matches `reference`'s relative path.
  static func uniqueFindMatch(
    for reference: AgentFileReference,
    in files: [OpenCodeAutocompleteFile],
    directory: String
  ) -> AgentFileReference.Target? {
    guard reference.isRelativeForFallback else { return nil }
    let rel = normalizedRelative(reference.path)
    guard !rel.isEmpty else { return nil }
    let isWindows = AgentFileReference.isWindowsAbsolute(directory)
    let needle = isWindows ? rel.lowercased() : rel
    let suffix = "/" + needle

    let matches = files.filter { file in
      let candidate = normalizedRelative(file.relativePath)
      let comparable = isWindows ? candidate.lowercased() : candidate
      return comparable == needle || comparable.hasSuffix(suffix)
    }
    guard matches.count == 1, let match = matches.first else { return nil }
    return AgentFileReference(path: match.relativePath, line: reference.line).target(in: directory)
  }
}