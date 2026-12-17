import Foundation

struct UploadedImage {
    let name: String
    let subfolder: String

    /// The value a LoadImage node expects for its "image" input.
    var loadImageValue: String { subfolder.isEmpty ? name : "\(subfolder)/\(name)" }
}

struct OutputImage {
    let filename: String
    let subfolder: String
    let type: String
}

enum HistoryResult {
    case pending
    case done([OutputImage])
    case failed(String)
}

enum ProgressEvent {
    case progress(promptId: String, value: Int, max: Int)
    case executing(promptId: String, nodeId: String?)

    var promptId: String {
        switch self {
        case .progress(let p, _, _), .executing(let p, _): return p
        }
    }
}

/// Minimal client for the ComfyUI HTTP API.
struct ComfyClient {
    let base: URL

    private static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 120
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: c)
    }()

    init(address: String) throws {
        base = try ComfyClient.normalize(address)
    }

    static func normalize(_ input: String) throws -> URL {
        var s = input.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasSuffix("/") { s.removeLast() }
        guard !s.isEmpty else { throw ComfyError("This server has no address set.") }
        let lower = s.lowercased()
        if !lower.hasPrefix("http://") && !lower.hasPrefix("https://") { s = "http://" + s }
        guard let url = URL(string: s), url.host != nil else {
            throw ComfyError("\"\(input)\" isn't a valid server address.")
        }
        return url
    }

    // MARK: Public API

    /// e.g. "ComfyUI 0.3.75 · NVIDIA GeForce RTX 4070 Ti SUPER"
    func systemInfo() async throws -> String {
        let o = try object(try await send(URLRequest(url: url("system_stats"))))
        let version = (o["system"] as? [String: Any])?["comfyui_version"] as? String ?? ""
        var device = ((o["devices"] as? [[String: Any]])?.first?["name"] as? String) ?? ""
        if let r = device.range(of: " : ") { device = String(device[..<r.lowerBound]) }
        device = device.replacingOccurrences(of: #"^cuda:\d+\s+"#, with: "", options: .regularExpression)
        return [version.isEmpty ? "ComfyUI" : "ComfyUI \(version)", device]
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
    }

    func uploadImage(_ data: Data, fileName: String, mime: String) async throws -> UploadedImage {
        let boundary = "Boundary-\(UUID().uuidString)"
        var body = Data()
        func append(_ s: String) { body.append(Data(s.utf8)) }

        append("--\(boundary)\r\nContent-Disposition: form-data; name=\"image\"; filename=\"\(fileName)\"\r\nContent-Type: \(mime)\r\n\r\n")
        body.append(data)
        append("\r\n")
        for (name, value) in [("overwrite", "true"), ("type", "input")] {
            append("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n")
        }
        append("--\(boundary)--\r\n")

        var r = URLRequest(url: url("upload/image"))
        r.httpMethod = "POST"
        r.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        r.httpBody = body

        let o = try object(try await send(r))
        guard let name = o["name"] as? String else { throw ComfyError("The server didn't return an uploaded file name.") }
        return UploadedImage(name: name, subfolder: o["subfolder"] as? String ?? "")
    }

    /// Queues a workflow (API format) and returns its prompt id.
    func queuePrompt(_ workflow: [String: Any], clientId: String) async throws -> String {
        let o = try object(try await send(try postJSON("prompt", ["prompt": workflow, "client_id": clientId])))
        guard let id = o["prompt_id"] as? String, !id.isEmpty else {
            throw ComfyError("ComfyUI didn't accept the workflow.")
        }
        return id
    }

    func history(_ promptId: String) async throws -> HistoryResult {
        let root = try object(try await send(URLRequest(url: url("history/\(promptId)"))))
        guard let entry = root[promptId] as? [String: Any] else { return .pending }
        let status = entry["status"] as? [String: Any]

        if status?["status_str"] as? String == "error" {
            for m in (status?["messages"] as? [[Any]]) ?? [] {
                guard let type = m.first as? String else { continue }
                if type == "execution_interrupted" { return .failed("Cancelled on the server.") }
                if type == "execution_error", m.count > 1, let d = m[1] as? [String: Any] {
                    let nodeType = d["node_type"] as? String ?? "Node"
                    let nodeId = d["node_id"].map { "\($0)" } ?? "?"
                    let msg = (d["exception_message"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    return .failed("\(nodeType) (node \(nodeId)) failed: \(msg)")
                }
            }
            return .failed("ComfyUI reported an error while running the workflow.")
        }

        guard let outputs = entry["outputs"] as? [String: Any] else { return .pending }
        var saved: [OutputImage] = []
        var previews: [OutputImage] = []
        for key in outputs.keys.sorted(by: Workflow.idLess) {
            guard let images = (outputs[key] as? [String: Any])?["images"] as? [[String: Any]] else { continue }
            for img in images {
                guard let fn = img["filename"] as? String, !fn.isEmpty else { continue }
                let out = OutputImage(filename: fn,
                                      subfolder: img["subfolder"] as? String ?? "",
                                      type: img["type"] as? String ?? "output")
                if out.type == "output" { saved.append(out) } else { previews.append(out) }
            }
        }
        // Prefer saved images; fall back to Preview Image output if that's all the workflow has.
        return .done(saved.isEmpty ? previews : saved)
    }

    func fetchImage(_ image: OutputImage) async throws -> Data {
        try await send(URLRequest(url: url("view", query: [
            URLQueryItem(name: "filename", value: image.filename),
            URLQueryItem(name: "subfolder", value: image.subfolder),
            URLQueryItem(name: "type", value: image.type),
        ])))
    }

    /// Removes the prompt from the queue if it's waiting, or interrupts it if it's running.
    func cancel(_ promptId: String) async {
        if let r = try? postJSON("queue", ["delete": [promptId]]) { _ = try? await send(r) }
        if let r = try? postJSON("interrupt", ["prompt_id": promptId]) { _ = try? await send(r) }
    }

    // MARK: Internals

    func url(_ path: String, query: [URLQueryItem] = []) -> URL {
        var u = base
        for part in path.split(separator: "/") { u.appendPathComponent(String(part)) }
        guard !query.isEmpty, var c = URLComponents(url: u, resolvingAgainstBaseURL: false) else { return u }
        c.queryItems = query
        // URLComponents leaves "+" alone, but servers read it as a space.
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return c.url ?? u
    }

    private func postJSON(_ path: String, _ body: [String: Any]) throws -> URLRequest {
        var r = URLRequest(url: url(path))
        r.httpMethod = "POST"
        r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        r.httpBody = try JSONSerialization.data(withJSONObject: body)
        return r
    }

    private func object(_ data: Data) throws -> [String: Any] {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw ComfyError("The server sent something that isn't JSON.")
        }
        return o
    }

    private func send(_ request: URLRequest) async throws -> Data {
        let result: (Data, URLResponse)
        do {
            result = try await ComfyClient.session.data(for: request)
        } catch let e as URLError where e.code == .cancelled {
            throw CancellationError()
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw ComfyError("Couldn't reach \(base.absoluteString) — \(error.localizedDescription)")
        }
        guard let http = result.1 as? HTTPURLResponse else {
            throw ComfyError("Unexpected response from the server.")
        }
        guard (200..<300).contains(http.statusCode) else {
            throw ComfyError(ComfyClient.httpError(http.statusCode, result.0))
        }
        return result.0
    }

    private static func httpError(_ code: Int, _ data: Data) -> String {
        var parts: [String] = []
        if let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            if let e = o["error"] as? [String: Any] {
                parts.append([e["message"] as? String, e["details"] as? String]
                    .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ": "))
            } else if let e = o["error"] as? String {
                parts.append(e)
            }
            if let ne = o["node_errors"] as? [String: Any] {
                for (id, v) in ne {
                    guard let n = v as? [String: Any] else { continue }
                    let cls = n["class_type"] as? String ?? ""
                    for e in (n["errors"] as? [[String: Any]]) ?? [] {
                        let line = "Node \(id) (\(cls)): \(e["message"] as? String ?? "") \(e["details"] as? String ?? "")"
                        parts.append(line.trimmingCharacters(in: .whitespaces))
                    }
                }
            }
        }
        parts = parts.filter { !$0.isEmpty }
        if parts.isEmpty {
            let text = String(decoding: data.prefix(300), as: UTF8.self)
            parts = [text.isEmpty ? "no details" : text]
        }
        return "Server returned HTTP \(code) — " + parts.joined(separator: "\n")
    }
}

/// Listens on ComfyUI's /ws socket for progress of our prompts.
final class ProgressSocket {
    private static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 3600
        return URLSession(configuration: c)
    }()

    private let task: URLSessionWebSocketTask
    private let onEvent: (ProgressEvent) -> Void

    init(client: ComfyClient, clientId: String, onEvent: @escaping (ProgressEvent) -> Void) {
        var c = URLComponents(url: client.url("ws"), resolvingAgainstBaseURL: false)!
        c.scheme = (c.scheme == "https") ? "wss" : "ws"
        c.queryItems = [URLQueryItem(name: "clientId", value: clientId)]
        task = ProgressSocket.session.webSocketTask(with: c.url!)
        self.onEvent = onEvent
        task.resume()
        receive()
    }

    private func receive() {
        task.receive { [weak self] result in
            guard let self, case .success(let message) = result else { return }
            if case .string(let text) = message { self.handle(text) }
            self.receive()
        }
    }

    private func handle(_ text: String) {
        guard let o = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any],
              let d = o["data"] as? [String: Any] else { return }
        let pid = d["prompt_id"] as? String ?? ""
        switch o["type"] as? String {
        case "progress":
            onEvent(.progress(promptId: pid, value: d["value"] as? Int ?? 0, max: d["max"] as? Int ?? 0))
        case "executing":
            let node = d["node"]
            let nodeId: String? = (node == nil || node is NSNull) ? nil : "\(node!)"
            onEvent(.executing(promptId: pid, nodeId: nodeId))
        default:
            break
        }
    }

    func close() {
        task.cancel(with: .normalClosure, reason: nil)
    }
}
