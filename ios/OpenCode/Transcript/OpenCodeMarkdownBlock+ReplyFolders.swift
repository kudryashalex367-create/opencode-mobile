import Foundation

nonisolated extension OpenCodeMarkdownBlock {
  /// Attaches each relative inline-code file mention in a reply to the last
  /// absolute, `~/`, or Windows folder named before it in the same reply, and
  /// keeps one card per distinct file (same name under different folders stays
  /// distinct). `committedCount` is how many leading blocks were committed by
  /// a stream; the returned count is how many of those survive here.
  static func attachingReplyFolders(
    to blocks: [OpenCodeMarkdownBlock],
    committedCount: Int = 0
  ) -> (blocks: [OpenCodeMarkdownBlock], committedCount: Int) {
    var result: [OpenCodeMarkdownBlock] = []
    result.reserveCapacity(blocks.count)
    var currentFolder: String?
    var pendingHints: [AgentFileReference] = []
    var seenCards: Set<String> = []
    var committedOutput = 0

    func append(_ kind: OpenCodeMarkdownBlock.Kind, rawIndex: Int) {
      result.append(OpenCodeMarkdownBlock(id: result.count, kind: kind))
      if rawIndex < committedCount { committedOutput += 1 }
    }

    for (rawIndex, block) in blocks.enumerated() {
      switch block.kind {
      case let .paragraph(text):
        var text = text
        var hints: [AgentFileReference] = []
        attachingReplyFolder(to: &text, currentFolder: &currentFolder, hints: &hints)
        pendingHints = hints
        append(.paragraph(text), rawIndex: rawIndex)
      case let .numberedItem(marker, text):
        var text = text
        var hints: [AgentFileReference] = []
        attachingReplyFolder(to: &text, currentFolder: &currentFolder, hints: &hints)
        pendingHints = hints
        append(.numberedItem(marker: marker, text), rawIndex: rawIndex)
      case let .listItem(marker, level, text):
        var text = text
        var hints: [AgentFileReference] = []
        attachingReplyFolder(to: &text, currentFolder: &currentFolder, hints: &hints)
        pendingHints = hints
        append(.listItem(marker: marker, level: level, text), rawIndex: rawIndex)
      case let .blockquote(text):
        var text = text
        var hints: [AgentFileReference] = []
        attachingReplyFolder(to: &text, currentFolder: &currentFolder, hints: &hints)
        pendingHints = hints
        append(.blockquote(text), rawIndex: rawIndex)
      case let .heading(level, text):
        var text = text
        var hints: [AgentFileReference] = []
        attachingReplyFolder(to: &text, currentFolder: &currentFolder, hints: &hints)
        pendingHints = hints
        append(.heading(level: level, text), rawIndex: rawIndex)
      case let .table(header, rows):
        var hints: [AgentFileReference] = []
        let newHeader = header.map { cell -> AttributedString in
          var cell = cell
          attachingReplyFolder(to: &cell, currentFolder: &currentFolder, hints: &hints)
          return cell
        }
        let newRows = rows.map { row in
          row.map { cell -> AttributedString in
            var cell = cell
            attachingReplyFolder(to: &cell, currentFolder: &currentFolder, hints: &hints)
            return cell
          }
        }
        pendingHints = hints
        append(.table(header: newHeader, rows: newRows), rawIndex: rawIndex)
      case let .files(files):
        var used: Set<Int> = []
        let hinted = files.map { file -> AgentFileReference in
          guard file.replyFolder == nil, file.isRelativeForFallback else { return file }
          let match = pendingHints.indices.first {
            !used.contains($0) && pendingHints[$0].path == file.path && pendingHints[$0].line == file.line
          } ?? pendingHints.indices.first {
            !used.contains($0) && pendingHints[$0].path == file.path
          }
          guard let match else { return file }
          used.insert(match)
          return pendingHints[match]
        }
        pendingHints = []
        var kept: [AgentFileReference] = []
        for file in hinted {
          let key = (file.replyFolder ?? "") + "\0" + file.path
          if seenCards.insert(key).inserted { kept.append(file) }
        }
        if !kept.isEmpty { append(.files(kept), rawIndex: rawIndex) }
      default:
        pendingHints = []
        append(block.kind, rawIndex: rawIndex)
      }
    }
    for index in result.indices { result[index].id = index }
    return (result, committedOutput)
  }

  private static func attachingReplyFolder(
    to text: inout AttributedString,
    currentFolder: inout String?,
    hints: inout [AgentFileReference]
  ) {
    struct Change {
      var range: Range<AttributedString.Index>
      var file: AgentFileReference
    }
    var changes: [Change] = []
    for run in text.runs {
      let isInlineCode = run.inlinePresentationIntent?.contains(.code) == true && run.languageIdentifier == nil
      if isInlineCode,
         run.link == nil || run.link?.scheme == AgentFileReference.linkScheme,
         let folder = AgentFileReference.folder(fromInlineCode: String(text[run.range].characters)) {
        currentFolder = folder
        continue
      }
      guard let url = run.link, url.scheme == AgentFileReference.linkScheme,
            var file = AgentFileReference(linkURL: url) else { continue }
      if AgentFileReference.isInferredInlineLink(url),
         file.replyFolder == nil, file.isRelativeForFallback, let currentFolder {
        file.replyFolder = currentFolder
        changes.append(Change(range: run.range, file: file))
      }
      if file.kind.showsCard { hints.append(file) }
    }
    for change in changes { text[change.range].link = change.file.linkURL }
  }
}
