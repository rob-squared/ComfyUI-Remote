import Foundation

struct NodeInfo: Identifiable, Hashable {
    let id: String
    let classType: String
    let title: String

    var label: String { "#\(id) · \(title)" }
}

/// A ComfyUI workflow in API format (Workflow → Export (API)).
/// Knows which nodes can take the picture and the prompt, and builds the graph to send.
final class Workflow {
    private let graph: [String: Any]
    let nodes: [NodeInfo]
    let imageNodes: [NodeInfo]
    let textNodes: [NodeInfo]

    /// String inputs that hold prompt text (CLIPTextEncode, Flux, SDXL, Qwen Image Edit, etc.).
    static let promptKeys = ["text", "prompt", "t5xxl", "clip_l", "text_g", "text_l"]
    /// Extra string inputs that count as prompt text on String / Primitive / Text nodes.
    static let stringValueKeys = ["value", "string", "text_multiline", "prompt_text"]
    static let seedKeys = ["seed", "noise_seed"]

    private init(graph: [String: Any]) {
        self.graph = graph
        var all: [NodeInfo] = []
        for (id, value) in graph {
            guard let node = value as? [String: Any],
                  let cls = node["class_type"] as? String, !cls.isEmpty else { continue }
            let metaTitle = (node["_meta"] as? [String: Any])?["title"] as? String
            let title = (metaTitle?.isEmpty == false) ? metaTitle! : cls
            all.append(NodeInfo(id: id, classType: cls, title: title))
        }
        all.sort { Workflow.idLess($0.id, $1.id) }
        nodes = all
        imageNodes = all.filter { Workflow.inputs(in: graph, $0.id)?["image"] is String }
        textNodes = all.filter { !Workflow.textKeys(in: graph, $0.id).isEmpty }
    }

    // MARK: Helpers

    static func idLess(_ a: String, _ b: String) -> Bool {
        switch (Int(a), Int(b)) {
        case let (x?, y?): return x < y
        case (.some, .none): return true
        case (.none, .some): return false
        default: return a < b
        }
    }

    private static func inputs(in g: [String: Any], _ id: String) -> [String: Any]? {
        (g[id] as? [String: Any])?["inputs"] as? [String: Any]
    }

    private func inputs(_ id: String) -> [String: Any]? { Workflow.inputs(in: graph, id) }

    /// For an If/Else switch node, the input it currently passes through ("on_true" / "on_false").
    private static func activeSwitchKey(_ inp: [String: Any]) -> String? {
        guard let n = inp["switch"] as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID(),
              inp["on_true"] != nil || inp["on_false"] != nil else { return nil }
        return n.boolValue ? "on_true" : "on_false"
    }

    /// The inputs of a node that hold prompt text. Covers text encoders ("text", "prompt", …),
    /// String / Primitive nodes ("value", "string") that feed an encoder through a link, and the
    /// active branch of an If/Else switch when that branch is typed-in text.
    private static func textKeys(in g: [String: Any], _ id: String) -> [String] {
        guard let inp = inputs(in: g, id) else { return [] }
        if let key = activeSwitchKey(inp) { return inp[key] is String ? [key] : [] }
        let cls = ((g[id] as? [String: Any])?["class_type"] as? String ?? "").lowercased()
        let isStringNode = ["string", "text", "prompt", "primitive"].contains { cls.contains($0) }
        let keys = isStringNode ? promptKeys + stringValueKeys : promptKeys
        return keys.filter { inp[$0] is String }
    }

    /// A link in API format is [sourceNodeId, outputIndex].
    private static func linkSource(_ value: Any?) -> String? {
        guard let arr = value as? [Any], arr.count == 2, arr[1] is NSNumber else { return nil }
        return arr[0] as? String ?? "\(arr[0])"
    }

    private static func isNumber(_ value: Any?) -> Bool {
        guard let n = value as? NSNumber else { return false }
        return CFGetTypeID(n) != CFBooleanGetTypeID()
    }

    // MARK: Queries

    func title(_ id: String) -> String? { nodes.first { $0.id == id }?.title }

    func textOf(_ id: String) -> String {
        guard let key = Workflow.textKeys(in: graph, id).first else { return "" }
        return inputs(id)?[key] as? String ?? ""
    }

    func defaultImageNode() -> String? {
        (imageNodes.first { $0.classType == "LoadImage" } ?? imageNodes.first)?.id
    }

    /// Follows a sampler's "positive" input back to the text node that feeds it, passing through
    /// encoders whose text comes from a separate String/Primitive node.
    func defaultPromptNode() -> String? {
        let textIds = Set(textNodes.map(\.id))
        for n in nodes {
            if let start = Workflow.linkSource(inputs(n.id)?["positive"]),
               let found = traceUp(from: start, targets: textIds) {
                return found
            }
        }
        // No sampler link to follow: take the first text node that doesn't feed a "negative" input.
        let negative = Set(nodes.compactMap { n in
            Workflow.linkSource(inputs(n.id)?["negative"]).flatMap { traceUp(from: $0, targets: textIds) }
        })
        return (textNodes.first { !negative.contains($0.id) && !$0.title.localizedCaseInsensitiveContains("negative") }
            ?? textNodes.first { !negative.contains($0.id) }
            ?? textNodes.first)?.id
    }

    private func traceUp(from start: String, targets: Set<String>) -> String? {
        var seen = Set<String>()
        var queue = [start]
        while !queue.isEmpty && seen.count < 100 {
            let id = queue.removeFirst()
            if !seen.insert(id).inserted { continue }
            if targets.contains(id) { return id }
            guard let inp = inputs(id) else { continue }
            // A switch only passes one branch through, so don't wander into the other one.
            let keys = Workflow.activeSwitchKey(inp).map { [$0] } ?? inp.keys.sorted()
            for key in keys {
                if let src = Workflow.linkSource(inp[key]) { queue.append(src) }
            }
        }
        return nil
    }

    // MARK: Build

    func build(imageNodeId: String?, imageValue: String?, promptNodeId: String?,
               prompt: String, randomizeSeeds: Bool) throws -> [String: Any] {
        var g = graph

        func edit(_ id: String, _ change: (inout [String: Any]) -> Void) -> Bool {
            guard var node = g[id] as? [String: Any], var inp = node["inputs"] as? [String: Any] else { return false }
            change(&inp)
            node["inputs"] = inp
            g[id] = node
            return true
        }

        if let id = imageNodeId, let value = imageValue {
            guard edit(id, { $0["image"] = value }) else {
                throw ComfyError("Picture node #\(id) isn't in the workflow any more.")
            }
        }

        if let id = promptNodeId {
            let keys = Workflow.textKeys(in: graph, id)
            let ok = edit(id) { inp in
                for k in keys { inp[k] = prompt }
            }
            guard ok else { throw ComfyError("Prompt node #\(id) isn't in the workflow any more.") }

            // Workflows often hold the same prompt in more than one place (e.g. a switch's
            // typed-in text and a prompt enhancer's input). Update every copy so it doesn't
            // matter which branch is switched on.
            let original = textOf(id)
            if !original.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                let mirrorKeys = Workflow.promptKeys + Workflow.stringValueKeys + ["on_true", "on_false"]
                for n in textNodes where n.id != id {
                    _ = edit(n.id) { inp in
                        for k in mirrorKeys where (inp[k] as? String) == original { inp[k] = prompt }
                    }
                }
            }
        }

        if randomizeSeeds {
            for id in Array(g.keys) {
                _ = edit(id) { inp in
                    for k in Workflow.seedKeys where Workflow.isNumber(inp[k]) {
                        inp[k] = Int64.random(in: 0..<(Int64(1) << 50))
                    }
                }
            }
        }
        return g
    }

    // MARK: Parse

    static func parse(_ data: Data) throws -> Workflow {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw ComfyError("That file isn't valid JSON.")
        }
        if root["nodes"] is [Any], root["links"] != nil {
            throw ComfyError("This is a regular ComfyUI workflow file, not the API format. In ComfyUI choose Workflow → Export (API) and import that file instead.")
        }
        let graph: [String: Any]
        if let p = root["prompt"] as? [String: Any], looksLikeGraph(p) {
            graph = p
        } else {
            graph = root
        }
        guard looksLikeGraph(graph) else {
            throw ComfyError("No ComfyUI nodes found in that file. Export it with Workflow → Export (API).")
        }
        return Workflow(graph: graph)
    }

    private static func looksLikeGraph(_ o: [String: Any]) -> Bool {
        o.values.contains { ($0 as? [String: Any])?["class_type"] != nil }
    }
}
