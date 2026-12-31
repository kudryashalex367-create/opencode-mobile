import ComposableArchitecture
import Foundation
import Testing
@testable import OpenCode

/// A server's files, answered from memory, for the reply-folder lookup tests.
private nonisolated final class FakeFiles: Sendable {
  let answers = LockIsolated<[String: MediaChecker.Answer]>([:])
  let listings = LockIsolated<[String: FolderListingScanner.Presence]>([:])
  let serverHome = LockIsolated<String?>(nil)
  let reads = LockIsolated<[String]>([])
  let listed = LockIsolated<[String]>([])
  let finds = LockIsolated<[String]>([])

  static func media(_ path: String) -> ResolvedMedia {
    let reference = AgentFileReference(path: path)
    return ResolvedMedia(reference: reference, kind: reference.kind, pixelSize: nil)
  }

  var checker: MediaChecker {
    MediaChecker(
      read: { [self] read in
        let path = read.target?.absolutePath ?? read.reference.path
        reads.withValue { $0.append(path) }
        return switch answers.value[path] {
        case let .found(media)?: .found(ResolvedMedia(reference: read.reference, kind: read.reference.kind, pixelSize: media.pixelSize))
        case let answer?: answer
        case nil: .missing
        }
      },
      presence: { [self] target, _ in
        listed.withValue { $0.append(target.absolutePath) }
        return listings.value[target.absolutePath] ?? .missing
      },
      find: { [self] _, _, query in
        finds.withValue { $0.append(query) }
        return []
      },
      home: { [self] _ in serverHome.value }
    )
  }
}

@MainActor
struct AgentFileReplyFolderTests {
  private nonisolated static let box = OpenCodeServer(url: "https://box", username: "opencode", password: "pw")
  private nonisolated static let work = "/Users/alex/work"

  private func availability(_ files: FakeFiles) -> MediaAvailability {
    MediaAvailability(
      checker: files.checker, sizes: .inMemory,
      sleep: { _ in try await Task.sleep(for: .seconds(600)) }
    )
  }

  @Test func replyFolderGivesEachMentionItsOwnTargetAndIdentity() throws {
    let first = AgentFileReference(path: "shot.png", replyFolder: "/tmp/a/")
    let second = AgentFileReference(path: "shot.png", replyFolder: "/tmp/b/")
    #expect(first != second && first.id != second.id && first.zoomSourceID != second.zoomSourceID)
    #expect(first.target(in: Self.work)
      == .init(location: "/tmp/a", relativePath: "shot.png", absolutePath: "/tmp/a/shot.png"))
    #expect(second.target(in: Self.work)?.absolutePath == "/tmp/b/shot.png")
    #expect(first.withoutReplyFolder.target(in: Self.work)?.absolutePath == "\(Self.work)/shot.png")
    #expect(AgentFileReference(path: "shot.png").target(in: Self.work)?.absolutePath == "\(Self.work)/shot.png")

    let folderFile = AgentFileReference(path: "shot.png", line: 2, replyFolder: "/tmp/a/")
    #expect(AgentFileReference(linkURL: folderFile.linkURL) == folderFile)
    #expect(AgentFileReference(linkURL: folderFile.linkURL)?.replyFolder == "/tmp/a/")

    let tilde = AgentFileReference(path: "sample.png", replyFolder: "~/renders/")
    #expect(tilde.isTildePath)
    #expect(tilde.target(in: "/srv/app") == nil)
    #expect(tilde.target(in: "/srv/app", home: "/home/alex")?.absolutePath == "/home/alex/renders/sample.png")

    let blocks = OpenCodeMarkdownBlock.blocks(
      from: "In `/tmp/a/`: `shot.png`.", inlineCache: nil, nativeMermaid: false
    )
    let decoded = try JSONDecoder().decode([OpenCodeMarkdownBlock].self, from: JSONEncoder().encode(blocks))
    #expect(decoded.map(\.kind) == blocks.map(\.kind))
  }

  @Test func replyFolderBeatsOlderToolCandidateAndStillFindsRootFile() async {
    let files = FakeFiles()
    files.listings.setValue(["/tmp/renders/shot.png": .present])
    files.answers.setValue([
      "\(Self.work)/old/shot.png": .found(FakeFiles.media("old/shot.png")),
      "\(Self.work)/logo.png": .found(FakeFiles.media("logo.png")),
    ])
    let store = availability(files)
    let shot = AgentFileReference(path: "shot.png", replyFolder: "/tmp/renders/")
    let state = await store.resolve(
      shot, server: Self.box, directory: Self.work,
      fallbackPaths: ["\(Self.work)/old/shot.png"]
    )
    #expect(state.media?.reference == shot)
    if case .deferredOutside = state {} else { Issue.record("Expected the reply folder's outside file, got \(state)") }
    #expect(files.listed.value == ["/tmp/renders/shot.png"])
    #expect(files.reads.value.isEmpty, "an older in-session tool path never beats an explicit reply folder")
    #expect(files.finds.value.isEmpty)

    // A bare name after a reply folder still resolves at the session root when the folder lacks it.
    let logo = AgentFileReference(path: "logo.png", replyFolder: "/tmp/renders/")
    let root = await store.resolve(
      logo, server: Self.box, directory: Self.work,
      fallbackPaths: ["\(Self.work)/old/logo.png"]
    )
    #expect(root.media?.reference.path == "logo.png")
    #expect(root.media?.reference.replyFolder == nil)
    #expect(Array(files.listed.value.suffix(1)) == ["/tmp/renders/logo.png"])
    #expect(files.reads.value == ["\(Self.work)/logo.png"])
  }

  @Test func ambiguousToolCandidatesAreNotAutoPicked() async {
    let files = FakeFiles()
    files.answers.setValue([
      "\(Self.work)/a/out.png": .found(FakeFiles.media("out.png")),
      "\(Self.work)/b/out.png": .found(FakeFiles.media("out.png")),
    ])
    let store = availability(files)
    let state = await store.resolve(
      AgentFileReference(path: "out.png"), server: Self.box, directory: Self.work,
      fallbackPaths: ["\(Self.work)/a/out.png", "\(Self.work)/b/out.png"]
    )
    #expect(state == .missing(generation: 0))
    #expect(files.reads.value == ["\(Self.work)/out.png"], "neither ambiguous candidate is read")
    #expect(files.finds.value.isEmpty, "ambiguity is not handed to find")

    // One in-session and one outside candidate also stay unresolved without an explicit reply folder.
    let mixed = FakeFiles()
    mixed.answers.setValue(["\(Self.work)/a/out.png": .found(FakeFiles.media("out.png"))])
    mixed.listings.setValue(["/tmp/b/out.png": .present])
    let mixedStore = availability(mixed)
    let mixedState = await mixedStore.resolve(
      AgentFileReference(path: "out.png"), server: Self.box, directory: Self.work,
      fallbackPaths: ["/Users/alex/work/a/out.png", "/tmp/b/out.png"]
    )
    #expect(mixedState == .missing(generation: 0))
    #expect(mixed.reads.value == ["\(Self.work)/out.png"])
    #expect(mixed.listed.value.isEmpty)
    #expect(mixed.finds.value.isEmpty)
  }

  @Test func tildeReplyFolderUsesServerHomeWhenDirectoryDoesNot() async {
    let files = FakeFiles()
    files.serverHome.setValue("/home/alex")
    files.listings.setValue(["/home/alex/renders/sample.png": .present])
    let store = availability(files)
    let reference = AgentFileReference(path: "sample.png", replyFolder: "~/renders/")
    let state = await store.resolve(reference, server: Self.box, directory: "/srv/app")
    #expect(state.media?.reference == reference)
    if case .deferredOutside = state {} else { Issue.record("Expected the reply folder's outside file, got \(state)") }
    #expect(files.listed.value == ["/home/alex/renders/sample.png"])
  }

  @Test func explicitOutsideReplyFolderBeatsOlderInSessionToolCandidate() async throws {
    let items: [OpenCodeTranscriptItem] = [
      .tool(id: "t1", call: OpenCodeToolCall(
        callID: "c1", name: "write", status: .completed,
        input: .object(["filePath": .string("/Users/alex/work/old/shot.png")]),
        output: [], error: nil, metadata: [:]
      )),
    ]
    let fallbacks = AgentFileLookup.transcriptCandidates(from: items, directory: Self.work)
    #expect(fallbacks == ["/Users/alex/work/old/shot.png"])
    let fixture = WireFixture { request in
      if request.path == "/api/location" {
        return .json(status: 200, body: #"{"directory":"/srv/app"}"#)
      }
      if request.path == "/api/fs/read/renders/shot.png", request.queryValue("location[directory]") == "/tmp" {
        return .json(status: 200, body: "PNG", headers: ["Content-Type": "image/png"])
      }
      if request.path == "/api/fs/read/shot.png", request.queryValue("location[directory]") == "/tmp/renders" {
        return .json(status: 200, body: "PNG", headers: ["Content-Type": "image/png"])
      }
      if request.path == "/api/fs/read/old/shot.png" {
        return .json(status: 200, body: "old", headers: ["Content-Type": "image/png"])
      }
      return .status(404)
    }
    defer { fixture.close() }
    let file = ViewerFile(
      reference: AgentFileReference(path: "shot.png", replyFolder: "/tmp/renders/"),
      directory: "/srv/app",
      fallbackPaths: fallbacks
    )
    let (resolved, probed) = try await withDependencies {
      $0.openCodeClient = .liveValue
    } operation: {
      let resolved = try await file.resolveRequest(server: fixture.server, client: .liveValue)
      let probed = try await resolved.file.probeWithFallback(
        request: resolved.request, server: fixture.server, client: .liveValue
      )
      return (resolved, probed)
    }
    #expect(probed.file.target?.absolutePath == "/tmp/renders/shot.png")
    let requestedReplyFolder = fixture.requests.contains {
      $0.path == "/api/fs/read/renders/shot.png" && $0.queryValue("location[directory]") == "/tmp"
    }
    let requestedOldToolPath = fixture.requests.contains { $0.path.hasPrefix("/api/fs/read/old/") }
    #expect(requestedReplyFolder)
    #expect(!requestedOldToolPath)
  }

  @Test func unresolvedTildePlayerAndTileKeysKeepReplyFolderIdentity() {
    let directory = "/srv/app"
    let first = AgentFileReference(path: "clip.mp4", replyFolder: "~/a/")
    let second = AgentFileReference(path: "clip.mp4", replyFolder: "~/b/")
    #expect(first.target(in: directory) == nil && second.target(in: directory) == nil)
    #expect(InlineVideoPlayerController.key(for: first, server: Self.box, directory: directory)
      != InlineVideoPlayerController.key(for: second, server: Self.box, directory: directory))
    #expect(InlineAudioPlayerController.Key(file: first, server: Self.box, directory: directory)
      != InlineAudioPlayerController.Key(file: second, server: Self.box, directory: directory))
    #expect(SessionMediaTileLoader.key(first, server: Self.box, directory: directory)
      != SessionMediaTileLoader.key(second, server: Self.box, directory: directory))
  }

  @Test func directPathStateAndReplyFolderFallbackStateStaySeparate() async {
    let root = "\(Self.work)/shot.png"
    let literal = AgentFileReference(path: "/tmp/a/shot.png")
    let hinted = AgentFileReference(path: "shot.png", replyFolder: "/tmp/a/")

    let directFirst = FakeFiles()
    directFirst.answers.setValue([root: .found(FakeFiles.media("shot.png"))])
    let directStore = availability(directFirst)
    #expect(await directStore.resolve(literal, server: Self.box, directory: Self.work) == .missing(generation: 0))
    let hintedState = await directStore.resolve(hinted, server: Self.box, directory: Self.work)
    #expect(hintedState.media?.reference.path == "shot.png")
    #expect(hintedState.media?.reference.replyFolder == nil)

    let hintedFirst = FakeFiles()
    hintedFirst.answers.setValue([root: .found(FakeFiles.media("shot.png"))])
    let hintedStore = availability(hintedFirst)
    #expect(await hintedStore.resolve(hinted, server: Self.box, directory: Self.work).media?.reference.path == "shot.png")
    #expect(await hintedStore.resolve(literal, server: Self.box, directory: Self.work) == .missing(generation: 0))
  }

  @Test func unresolvedTildeReplyFolderDoesNotFallThroughToRootFile() async {
    let files = FakeFiles()
    files.answers.setValue(["\(Self.work)/out.png": .found(FakeFiles.media("out.png"))])
    let store = availability(files)
    let hinted = AgentFileReference(path: "out.png", replyFolder: "~/a/")
    let state = await store.resolve(hinted, server: Self.box, directory: Self.work)
    if case let .deferredOutside(media) = state {
      #expect(media.reference == hinted)
    } else {
      Issue.record("Expected an unresolved tilde hint to stay indeterminate, got \(state)")
    }
    #expect(files.reads.value.isEmpty)
    #expect(files.listings.value.isEmpty)
  }

  @Test func unresolvedTildeToolCandidateDoesNotSelectAnother() async {
    let files = FakeFiles()
    files.answers.setValue(["/srv/app/b/out.png": .found(FakeFiles.media("out.png"))])
    let store = availability(files)
    let state = await store.resolve(
      AgentFileReference(path: "out.png"), server: Self.box, directory: "/srv/app",
      fallbackPaths: ["~/a/out.png", "/srv/app/b/out.png"]
    )
    if case let .deferredOutside(media) = state {
      #expect(media.reference.path == "out.png" && media.reference.replyFolder == nil)
    } else {
      Issue.record("Expected an unresolved tilde candidate to stay indeterminate, got \(state)")
    }
    #expect(files.reads.value == ["/srv/app/out.png"])
  }

  @Test func embeddedImagesMatchFolderedMentionsByIdentity() {
    func cardIdentities(_ markdown: String) -> Set<String> {
      let blocks = OpenCodeMarkdownBlock.blocks(from: markdown, inlineCache: nil, nativeMermaid: false)
      return Set(blocks.flatMap { block -> [AgentFileReference] in
        if case let .files(files) = block.kind { return files.filter { $0.kind == .image } }
        return []
      }.map(\.identityPath))
    }
    let kept = cardIdentities("""
    ![root](shot.png)

    In `/tmp/a/`: `shot.png`. In `/tmp/b/`: `shot.png`.
    """)
    #expect(kept == ["/tmp/a/shot.png", "/tmp/b/shot.png"])
    let suppressed = cardIdentities("""
    ![](/tmp/a/shot.png)

    In `/tmp/a/`: `shot.png`. In `/tmp/b/`: `shot.png`.
    """)
    #expect(suppressed == ["/tmp/b/shot.png"])
  }

  @Test func literalTildeAndReplyFolderMentionsKeepSeparateStates() async {
    let directory = "/srv/app"
    let root = "\(directory)/clip.mp4"
    let literal = AgentFileReference(path: "~/a/clip.mp4")
    let hinted = AgentFileReference(path: "clip.mp4", replyFolder: "~/a/")

    let literalFirst = FakeFiles()
    literalFirst.serverHome.setValue("/home/alex")
    literalFirst.answers.setValue([root: .found(FakeFiles.media("clip.mp4"))])
    let literalStore = availability(literalFirst)
    #expect(await literalStore.resolve(literal, server: Self.box, directory: directory) == .missing(generation: 0))
    let hintedHit = await literalStore.resolve(hinted, server: Self.box, directory: directory)
    #expect(hintedHit.media?.reference.path == "clip.mp4")

    let hintedFirst = FakeFiles()
    hintedFirst.serverHome.setValue("/home/alex")
    hintedFirst.answers.setValue([root: .found(FakeFiles.media("clip.mp4"))])
    let hintedStore = availability(hintedFirst)
    #expect(await hintedStore.resolve(hinted, server: Self.box, directory: directory).media?.reference.path == "clip.mp4")
    #expect(await hintedStore.resolve(literal, server: Self.box, directory: directory) == .missing(generation: 0))
  }

  @Test func changedFallbackHintsInvalidateASettledAnswer() async {
    let a = "\(Self.work)/a/clip.mp4"
    let b = "\(Self.work)/b/clip.mp4"
    let reference = AgentFileReference(path: "clip.mp4")

    let files = FakeFiles()
    files.answers.setValue([a: .found(FakeFiles.media("clip.mp4"))])
    let store = availability(files)
    let first = await store.resolve(reference, server: Self.box, directory: Self.work, fallbackPaths: [a])
    #expect(first.media?.reference.path == "a/clip.mp4")
    let ambiguous = await store.resolve(reference, server: Self.box, directory: Self.work, fallbackPaths: [a, b])
    #expect(ambiguous == .missing(generation: 0))
    let overflow = await store.resolve(
      reference, server: Self.box, directory: Self.work,
      fallbackPaths: [AgentFileLookup.truncatedCandidate, a]
    )
    if case let .deferredOutside(media) = overflow {
      #expect(media.reference == reference)
    } else {
      Issue.record("Expected an incomplete hint list to stay indeterminate, got \(overflow)")
    }

    let watchFiles = FakeFiles()
    watchFiles.answers.setValue([a: .found(FakeFiles.media("clip.mp4"))])
    let watchedStore = availability(watchFiles)
    let token = UUID()
    watchedStore.watch(reference, server: Self.box, directory: Self.work, fallbackPaths: [a], token: token)
    #expect(await eventually { watchedStore.state(for: reference, server: Self.box, directory: Self.work).media?.reference.path == "a/clip.mp4" })
    watchedStore.watch(reference, server: Self.box, directory: Self.work, fallbackPaths: [a, b], token: token)
    #expect(await eventually { watchedStore.state(for: reference, server: Self.box, directory: Self.work).isMissing })
    watchedStore.unwatch(token: token)
  }

  @Test func markingMissingKeepsAResolvedFallbackHit() async {
    let files = FakeFiles()
    files.answers.setValue(["\(Self.work)/shot.png": .found(FakeFiles.media("shot.png"))])
    let store = availability(files)
    let hinted = AgentFileReference(path: "shot.png", replyFolder: "/tmp/a/")
    let hit = await store.resolve(hinted, server: Self.box, directory: Self.work)
    #expect(hit.media?.reference.path == "shot.png")

    store.markMissing(serverID: Self.box.persistenceID, absolutePath: "/tmp/a/shot.png")
    #expect(store.state(for: hinted, server: Self.box, directory: Self.work).media?.reference.path == "shot.png")
    #expect(await eventually {
      store.state(for: AgentFileReference(path: "/tmp/a/shot.png"), server: Self.box, directory: Self.work).isMissing
    })
  }

  @Test func serverHomeDecidesTildeReplyFolderForAvailabilityAndPlayback() async throws {
    let reference = AgentFileReference(path: "clip.mp4", replyFolder: "~/a/")
    let directory = "/home/bob/project"

    let files = FakeFiles()
    files.serverHome.setValue("/home/alice")
    files.listings.setValue(["/home/alice/a/clip.mp4": .present])
    let store = availability(files)
    let state = await store.resolve(reference, server: Self.box, directory: directory)
    #expect(state.media?.reference == reference)
    #expect(files.listed.value == ["/home/alice/a/clip.mp4"])

    let fixture = WireFixture { request in
      if request.path == "/api/location" {
        return .json(status: 200, body: #"{"directory":"/home/alice"}"#)
      }
      if request.path == "/api/fs/read/a/clip.mp4", request.queryValue("location[directory]") == "/home/alice" {
        return .json(status: 200, body: "PNG", headers: ["Content-Type": "image/png"])
      }
      return .status(404)
    }
    defer { fixture.close() }
    let file = ViewerFile(reference: reference, directory: directory, serverHome: "/home/bob")
    let resolved = try await withDependencies {
      $0.openCodeClient = .liveValue
    } operation: {
      try await file.resolveRequest(server: fixture.server, client: .liveValue)
    }
    #expect(resolved.file.target?.absolutePath == "/home/alice/a/clip.mp4")
    #expect(resolved.request.url?.path == "/api/fs/read/a/clip.mp4")
  }

  @Test func indeterminateFallbackPosterDoesNotPickAnotherFile() async {
    let name = "out-\(UUID().uuidString.lowercased()).mp4"
    let fixture = WireFixture { request in
      if request.path == "/api/location" {
        return .json(status: 200, body: #"{"directory":"/srv/app"}"#)
      }
      if request.path == "/api/fs/find" {
        let body = #"{"location":{"directory":"/srv/app"},"data":[{"path":"b/\#(name)","type":"file"}]}"#
        return .json(status: 200, body: body)
      }
      return .status(404)
    }
    defer { fixture.close() }
    let reference = AgentFileReference(path: name)
    let candidates = ["~/a/\(name)", "/srv/app/b/\(name)"]
    let result = await withDependencies {
      $0.openCodeClient = .liveValue
    } operation: {
      await VideoPosterLoader.load(
        reference, server: fixture.server, directory: "/srv/app",
        fallbackPaths: candidates, allowOutside: true
      )
    }
    #expect(result == nil)
    #expect(!fixture.requests.contains { $0.path == "/api/fs/find" })
  }
}
