import Foundation
import Testing
@testable import OpenCode

struct AgentFileReferenceInlineCodeTests {
  @Test func rejectsElidedAndExtensionOnlyPaths() {
    #expect(AgentFileReference.fromInlineCode(".../sample.png") == nil)
    #expect(AgentFileReference.fromInlineCode("…/sample.png") == nil)
    #expect(AgentFileReference.fromInlineCode("renders/.../sample.png") == nil)
    #expect(AgentFileReference.fromInlineCode(".360p.mp4") == nil)
    #expect(AgentFileReference.fromInlineCode(".codec2.mp4") == nil)
    #expect(AgentFileReference.fromInlineCode(".eslintrc.js")?.path == ".eslintrc.js")
    #expect(AgentFileReference.fromInlineCode(".flake8.ini")?.path == ".flake8.ini")
    #expect(AgentFileReference.fromInlineCode("renders/.config.json")?.path == "renders/.config.json")
  }
}

@MainActor
struct AgentFileLookupTests {
  private func inlineCodeLinks(in blocks: [OpenCodeMarkdownBlock]) -> [(text: String, file: AgentFileReference)] {
    var result: [(text: String, file: AgentFileReference)] = []
    func collect(_ text: AttributedString) {
      for run in text.runs {
        guard let intent = run.inlinePresentationIntent, intent.contains(.code),
              run.languageIdentifier == nil,
              let url = run.link, url.scheme == AgentFileReference.linkScheme,
              let file = AgentFileReference(linkURL: url) else { continue }
        result.append((String(text[run.range].characters), file))
      }
    }
    for block in blocks {
      switch block.kind {
      case let .paragraph(text), let .numberedItem(_, text), let .listItem(_, _, text),
           let .blockquote(text), let .heading(_, text):
        collect(text)
      case let .table(header, rows):
        for text in header + rows.flatMap({ $0 }) { collect(text) }
      default:
        break
      }
    }
    return result
  }

  private func cardFiles(in blocks: [OpenCodeMarkdownBlock]) -> [AgentFileReference] {
    blocks.flatMap { block -> [AgentFileReference] in
      if case let .files(files) = block.kind { return files }
      return []
    }
  }

  @Test func sameReplyDuplicateFilenamesStayDistinct() {
    let blocks = OpenCodeMarkdownBlock.blocks(
      from: "In `/tmp/a/`: `shot.png`. In `/tmp/b/`: `shot.png`, and `detail/frame.png`.",
      inlineCache: nil,
      nativeMermaid: false
    )
    let links = inlineCodeLinks(in: blocks)
    #expect(links.map { $0.text } == ["shot.png", "shot.png", "detail/frame.png"])
    #expect(links.map { $0.file.path } == ["shot.png", "shot.png", "detail/frame.png"])
    #expect(links[0].file.replyFolder == "/tmp/a/" && links[1].file.replyFolder == "/tmp/b/")
    #expect(links[2].file.replyFolder == "/tmp/b/")
    #expect(links[0].file.id != links[1].file.id)
    #expect(links[0].file.target(in: "/Users/alex/work")?.absolutePath == "/tmp/a/shot.png")
    #expect(links[1].file.target(in: "/Users/alex/work")?.absolutePath == "/tmp/b/shot.png")
    #expect(links[2].file.target(in: "/Users/alex/work")?.absolutePath == "/tmp/b/detail/frame.png")

    let cards = cardFiles(in: blocks).filter { $0.path == "shot.png" }
    #expect(cards.count == 2 && cards[0].replyFolder == "/tmp/a/" && cards[1].replyFolder == "/tmp/b/")
    #expect(cards[0].id != cards[1].id)
    #expect(cards[0].target(in: "/Users/alex/work")?.absolutePath == "/tmp/a/shot.png")
    #expect(cards[1].target(in: "/Users/alex/work")?.absolutePath == "/tmp/b/shot.png")
  }

  @Test func replyFoldersDoNotBleedAcrossReplies() {
    let first = OpenCodeMarkdownBlock.blocks(
      from: "Saved in `/tmp/a/`: `shot.png`.", inlineCache: nil, nativeMermaid: false
    )
    let second = OpenCodeMarkdownBlock.blocks(
      from: "Saved in `/tmp/b/`: `shot.png`.", inlineCache: nil, nativeMermaid: false
    )
    let third = OpenCodeMarkdownBlock.blocks(
      from: "See `shot.png` and `README.md`.", inlineCache: nil, nativeMermaid: false
    )
    #expect(inlineCodeLinks(in: first).first?.file.replyFolder == "/tmp/a/")
    #expect(inlineCodeLinks(in: second).first?.file.replyFolder == "/tmp/b/")
    #expect(inlineCodeLinks(in: third).allSatisfy { $0.file.replyFolder == nil })
    #expect(cardFiles(in: first).first?.replyFolder == "/tmp/a/")
    #expect(cardFiles(in: second).first?.replyFolder == "/tmp/b/")
    #expect(cardFiles(in: third).first?.replyFolder == nil)
    #expect(inlineCodeLinks(in: third).first?.file.target(in: "/Users/alex/work")?.absolutePath == "/Users/alex/work/shot.png")
    #expect(inlineCodeLinks(in: third).last?.file.target(in: "/Users/alex/work")?.absolutePath == "/Users/alex/work/README.md")

    let items: [OpenCodeTranscriptItem] = [
      .assistantMarkdown(id: "r1", blocks: first),
      .assistantMarkdown(id: "r2", blocks: second),
    ]
    let candidates = AgentFileLookup.transcriptCandidates(from: items, directory: "/Users/alex/work")
    #expect(!candidates.contains("/tmp/a/shot.png"))
    #expect(!candidates.contains("/tmp/b/shot.png"))
  }

  @Test func replyFolderOnlyAppliesToMentionsAfterIt() {
    let blocks = OpenCodeMarkdownBlock.blocks(
      from: "Before: `before.png`. Saved in `/Users/alex/renders/` as `sample.png`. In `~/shots/`: `clip.mp4`.",
      inlineCache: nil,
      nativeMermaid: false
    )
    let links = inlineCodeLinks(in: blocks)
    #expect(links[0].file.replyFolder == nil)
    #expect(links[1].file.replyFolder == "/Users/alex/renders/")
    #expect(links[2].file.replyFolder == "~/shots/")
    #expect(links[0].file.target(in: "/Users/alex/work")?.absolutePath == "/Users/alex/work/before.png")
    #expect(links[1].file.target(in: "/Users/alex/work")?.absolutePath == "/Users/alex/renders/sample.png")
    #expect(links[2].file.target(in: "/Users/alex/work")?.absolutePath == "/Users/alex/shots/clip.mp4")
    #expect(links.map { $0.text } == ["before.png", "sample.png", "clip.mp4"])
  }

  @Test func tildeReplyFolderResolvesWithServerHome() {
    let blocks = OpenCodeMarkdownBlock.blocks(
      from: "Saved to `~/renders/` as `sample.png`.", inlineCache: nil, nativeMermaid: false
    )
    let links = inlineCodeLinks(in: blocks)
    #expect(links.map { $0.text } == ["sample.png"])
    #expect(links.first?.file.replyFolder == "~/renders/")
    #expect(links.first?.file.isTildePath == true)
    #expect(links.first?.file.target(in: "/srv/app") == nil)
    #expect(links.first?.file.target(in: "/srv/app", home: "/home/alex")?.absolutePath == "/home/alex/renders/sample.png")
    #expect(cardFiles(in: blocks).first?.replyFolder == "~/renders/")
  }

  @Test func ambiguousToolPathCandidatesAreNotGuessed() {
    let directory = "/Users/alex/work"
    func match(_ candidates: [String], excluding: String? = nil) -> [String] {
      AgentFileLookup.matchingToolTargets(
        for: AgentFileReference(path: "out.png"), in: directory,
        candidates: candidates, excluding: excluding ?? "\(directory)/out.png"
      ).map(\.absolutePath)
    }
    // Two distinct exact paths (even one in-session and one outside) never auto-pick.
    #expect(match(["/Users/alex/a/out.png", "/Users/alex/b/out.png"]).isEmpty)
    #expect(match(["\(directory)/a/out.png", "/tmp/b/out.png"]).isEmpty)
    // Two distinct working directories never auto-pick either.
    #expect(match(["dir:/Users/alex/a", "dir:/Users/alex/b"]).isEmpty)
    // A unique exact path comes before a working-directory guess.
    #expect(match(["/Users/alex/renders/out.png", "dir:/Users/alex/out"]) == [
      "/Users/alex/renders/out.png", "/Users/alex/out/out.png",
    ])
    // One unique candidate still resolves, and duplicate mentions of it collapse.
    #expect(match(["/Users/alex/renders/out.png"]) == ["/Users/alex/renders/out.png"])
    #expect(match(["dir:/Users/alex/out"]) == ["/Users/alex/out/out.png"])
    #expect(match(["dir:/Users/alex/out", "dir:/Users/alex/out"]) == ["/Users/alex/out/out.png"])
    // A unique exact path keeps its place over an ambiguous pair of working directories.
    #expect(match(["/Users/alex/renders/out.png", "dir:/Users/alex/a", "dir:/Users/alex/b"]) == [
      "/Users/alex/renders/out.png",
    ])
    // The path that just 404ed is excluded before uniqueness is judged.
    #expect(match(["/Users/alex/a/out.png", "/Users/alex/b/out.png"], excluding: "/Users/alex/a/out.png") == [
      "/Users/alex/b/out.png",
    ])
  }

  @Test func tildeWorkingDirectoryCandidateExpandsWithServerHome() {
    let item: OpenCodeTranscriptItem = .tool(id: "t1", call: OpenCodeToolCall(
      callID: "c1", name: "shell", status: .completed,
      input: .object(["command": .string("make"), "workdir": .string("~/renders")]),
      output: [], error: nil, metadata: [:]
    ))
    let candidates = AgentFileLookup.transcriptCandidates(from: [item], directory: "/srv/app")
    #expect(candidates == ["dir:~/renders"])
    #expect(AgentFileLookup.hasTildeCandidate(candidates))
    let targets = AgentFileLookup.matchingToolTargets(
      for: AgentFileReference(path: "sample.png"), in: "/srv/app", home: "/home/alex",
      candidates: candidates, excluding: "/srv/app/sample.png"
    )
    #expect(targets.map(\.absolutePath) == ["/home/alex/renders/sample.png"])
  }

  @Test func executeToolCallsContributeStructuredPathsEvenAfterBounding() {
    let raw = OpenCodeJSONValue.array([
      .object([
        "tool": .string("read"), "status": .string("completed"),
        "input": .object(["path": .string("/Users/alex/project/renders/sample.png")]),
      ]),
      .object([
        "tool": .string("shell"), "status": .string("completed"),
        "input": .object(["command": .string("make"), "workdir": .string("/Users/alex/project/out")]),
      ]),
    ])
    let metadata = OpenCodeToolBounds.metadata(["toolCalls": raw])
    let item: OpenCodeTranscriptItem = .tool(id: "t1", call: OpenCodeToolCall(
      callID: "c1", name: "execute", status: .completed,
      input: .object(["code": .string("// /Users/alex/project/ignored.png")]),
      output: [], error: nil, metadata: metadata
    ))
    let candidates = AgentFileLookup.transcriptCandidates(from: [item], directory: "/Users/alex/project")
    #expect(candidates.contains("/Users/alex/project/renders/sample.png"))
    #expect(candidates.contains("dir:/Users/alex/project/out"))
    #expect(!candidates.contains("/Users/alex/project/ignored.png"))
    let targets = AgentFileLookup.matchingToolTargets(
      for: AgentFileReference(path: "sample.png"), in: "/Users/alex/project",
      candidates: candidates, excluding: "/Users/alex/project/sample.png"
    )
    #expect(targets.map(\.absolutePath) == [
      "/Users/alex/project/renders/sample.png", "/Users/alex/project/out/sample.png",
    ])
  }

  @Test func replyFolderDoesNotApplyToExplicitLinksWithCodeLabels() {
    let blocks = OpenCodeMarkdownBlock.blocks(
      from: "In `/tmp/a/`, see [`chart`](docs/chart.png).", inlineCache: nil, nativeMermaid: false
    )
    let links = inlineCodeLinks(in: blocks)
    #expect(links.count == 1)
    #expect(links.first?.file.path == "docs/chart.png")
    #expect(links.first?.file.replyFolder == nil)
    #expect(cardFiles(in: blocks).first?.replyFolder == nil)
    #expect(cardFiles(in: blocks).first?.target(in: "/work")?.absolutePath == "/work/docs/chart.png")
  }

  @Test func unresolvedTildeToolCandidateStaysIndeterminate() {
    let resolution = AgentFileLookup.toolTargetResolution(
      for: AgentFileReference(path: "out.png"), in: "/srv/app", home: nil,
      candidates: ["~/a/out.png", "/srv/app/b/out.png"],
      excluding: "/srv/app/out.png"
    )
    #expect(resolution == .indeterminate)
    #expect(AgentFileLookup.matchingToolTargets(
      for: AgentFileReference(path: "out.png"), in: "/srv/app", home: nil,
      candidates: ["~/a/out.png", "/srv/app/b/out.png"],
      excluding: "/srv/app/out.png"
    ).isEmpty)
  }

  @Test func overflowingScriptHintsKeepTruncationSignal() throws {
    let paths = ["/a/out.png"]
      + (0..<31).map { "/a/frame-\($0).png" }
      + ["/b/out.png"]
    let raw = OpenCodeJSONValue.array(paths.map { path in
      .object([
        "tool": .string("read"), "status": .string("completed"),
        "input": .object(["path": .string(path)]),
      ])
    })
    let metadata = OpenCodeToolBounds.metadata(["toolCalls": raw])
    let script = try #require(OpenCodeScriptCalls(metadata["toolCalls"]))
    #expect(script.isTally && script.calls.first?.filesTruncated == true)
    let item: OpenCodeTranscriptItem = .tool(id: "t1", call: OpenCodeToolCall(
      callID: "c1", name: "execute", status: .completed,
      input: .object(["code": .string("ignored")]),
      output: [], error: nil, metadata: metadata
    ))
    let candidates = AgentFileLookup.transcriptCandidates(from: [item], directory: "/work")
    #expect(candidates.contains(AgentFileLookup.truncatedCandidate))
    #expect(AgentFileLookup.matchingToolTargets(
      for: AgentFileReference(path: "out.png"), in: "/work",
      candidates: candidates, excluding: "/work/out.png"
    ).isEmpty)

    let overlong = "/" + String(repeating: "a", count: 1_100)
    let bounded = OpenCodeScriptCalls.paths(of: "read", input: ["path": .string(overlong)])
    #expect(bounded.files.isEmpty && bounded.filesTruncated, "A truncated prefix is never kept as a path")
  }

  @Test func compactPathHintsFitSharedMetadataBudget() throws {
    let paths = (0..<32).map { index in
      "/" + String(repeating: "a", count: 1_019) + String(format: "%04d", index)
    }
    let raw = OpenCodeJSONValue.array(paths.map { path in
      .object([
        "tool": .string("read"), "status": .string("completed"),
        "input": .object(["path": .string(path)]),
      ])
    })
    let metadata = OpenCodeToolBounds.metadata(["toolCalls": raw])
    let script = try #require(OpenCodeScriptCalls(metadata["toolCalls"]))
    #expect(script.isTally && script.calls.count == 1)
    #expect(script.calls[0].tool == "read")
    #expect(script.calls[0].status == .completed)
    #expect(script.calls[0].count == 32)
    #expect(script.calls[0].filesTruncated)
    #expect(OpenCodeToolBounds.metadata(metadata)["toolCalls"] == metadata["toolCalls"], "Bounding again changes nothing")
  }

  @Test func executeTallyKeepsStructuredPathHints() {
    let raw = OpenCodeJSONValue.array((0..<12).map { index in
      .object([
        "tool": .string("read"), "status": .string("completed"),
        "input": .object(["path": .string("/Users/alex/project/renders/frame-\(index).png")]),
      ])
    })
    let metadata = OpenCodeToolBounds.metadata(["toolCalls": raw])
    #expect(OpenCodeScriptCalls(metadata["toolCalls"])?.isTally == true)
    let item: OpenCodeTranscriptItem = .tool(id: "t1", call: OpenCodeToolCall(
      callID: "c1", name: "execute", status: .completed,
      input: .object(["code": .string("// /Users/alex/project/ignored.png")]),
      output: [], error: nil, metadata: metadata
    ))
    let candidates = AgentFileLookup.transcriptCandidates(from: [item], directory: "/Users/alex/project")
    #expect(candidates.contains("/Users/alex/project/renders/frame-11.png"))
    #expect(candidates.filter { $0.contains("/renders/frame-") }.count == 12)
  }

  @Test func tallyKeepsTruncationFromAnOverlongHint() throws {
    func read(_ path: String) -> OpenCodeJSONValue {
      .object([
        "tool": .string("read"), "status": .string("completed"),
        "input": .object(["path": .string(path)]),
      ])
    }
    let overlong = "/" + String(repeating: "a", count: 1_020) + "/out.png"
    var calls: [OpenCodeJSONValue] = [read("/a/out.png")]
    calls += (0..<9).map { read("/b/frame-\($0).png") }
    calls.append(read(overlong))
    let metadata = OpenCodeToolBounds.metadata(["toolCalls": .array(calls)])
    let script = try #require(OpenCodeScriptCalls(metadata["toolCalls"]))
    #expect(script.isTally)
    let tally = try #require(script.calls.first { $0.tool == "read" })
    #expect(tally.count == 11)
    #expect(tally.filesTruncated)

    let item: OpenCodeTranscriptItem = .tool(id: "t1", call: OpenCodeToolCall(
      callID: "c1", name: "execute", status: .completed,
      input: .object(["code": .string("ignored")]),
      output: [], error: nil, metadata: metadata
    ))
    let candidates = AgentFileLookup.transcriptCandidates(from: [item], directory: "/a")
    #expect(candidates.contains(AgentFileLookup.truncatedCandidate))
    #expect(AgentFileLookup.matchingToolTargets(
      for: AgentFileReference(path: "out.png"), in: "/a",
      candidates: candidates, excluding: "/a/out.png"
    ).isEmpty)
  }

  @Test func serverClippedPathPreviewsAreNotKeptAsHints() {
    let preview = "/srv/app/" + String(repeating: "x", count: 180) + "… [420 more chars]"
    let paths = OpenCodeScriptCalls.paths(of: "read", input: ["path": .string(preview)])
    #expect(paths.files.isEmpty && paths.filesTruncated)
    var truncated = false
    let readBack = OpenCodeScriptCalls.paths(.array([.string(preview)]), truncated: &truncated)
    #expect(readBack.isEmpty && truncated)
  }
}
