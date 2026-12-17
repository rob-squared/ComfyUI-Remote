import Foundation
import Observation
import PhotosUI
import SwiftUI

enum Phase { case editing, running, result }

struct ResultImage: Identifiable {
    let id = UUID()
    let fileName: String
    let data: Data
    let image: UIImage
}

@Observable
@MainActor
final class AppModel {
    static let maxHeight = 1000
    private static let timeout: TimeInterval = 30 * 60

    // Servers
    var servers: [Server] = []
    var selectedServerId: String?
    var serverDraft: ServerDraft?
    var serverStatus: [String: String] = [:]
    var testingServers: Set<String> = []

    // Workflow
    var workflow: Workflow?
    var workflowName: String?
    var imageNodeId: String?
    var promptNodeId: String?
    var randomizeSeed = true

    // Inputs
    var image: PreparedImage?
    var loadingImage = false
    var prompt = ""

    // Run
    var phase: Phase = .editing
    var runServerName = ""
    var status = ""
    var progress: Double?
    var results: [ResultImage] = []
    var errorText: String?

    // UI
    var message: String?
    var showSettings = false

    private let prefs = Prefs()
    @ObservationIgnored private var runTask: Task<Void, Never>?
    @ObservationIgnored private var runToken = UUID()
    @ObservationIgnored private var activePromptId: String?
    @ObservationIgnored private var activeClient: ComfyClient?

    init() {
        servers = prefs.servers
        let saved = prefs.selectedServerId
        selectedServerId = servers.contains { $0.id == saved } ? saved : servers.first?.id
        if let data = prefs.workflowJSON, let wf = try? Workflow.parse(data) {
            workflow = wf
            workflowName = prefs.workflowName
            imageNodeId = AppModel.resolve(wf.imageNodes.map(\.id), prefs.imageNodeId, wf.defaultImageNode())
            promptNodeId = AppModel.resolve(wf.textNodes.map(\.id), prefs.promptNodeId, wf.defaultPromptNode())
        }
        randomizeSeed = prefs.randomizeSeed
        prompt = prefs.lastPrompt
    }

    nonisolated private static func resolve(_ valid: [String], _ saved: String?, _ fallback: String?) -> String? {
        if saved == "" { return nil }
        if let saved, valid.contains(saved) { return saved }
        return fallback
    }

    // MARK: Derived

    var selectedServer: Server? { servers.first { $0.id == selectedServerId } }
    var needsImage: Bool { imageNodeId != nil }
    var canSubmit: Bool {
        selectedServer != nil && workflow != nil && phase != .running && !loadingImage && (!needsImage || image != nil)
    }

    // MARK: Servers

    func selectServer(_ id: String) {
        selectedServerId = id
        prefs.selectedServerId = id
        errorText = nil
    }

    func startAddServer() {
        serverDraft = ServerDraft(id: UUID().uuidString, name: "", url: "", isNew: true)
    }

    func startEditServer(_ server: Server) {
        serverDraft = ServerDraft(id: server.id, name: server.name, url: server.url, isNew: false)
    }

    func saveServer(draft: ServerDraft, name: String, url: String) {
        let address = url.trimmingCharacters(in: .whitespacesAndNewlines)
        do {
            _ = try ComfyClient.normalize(address)
        } catch {
            message = error.localizedDescription
            return
        }
        let server = Server(id: draft.id, name: name.trimmingCharacters(in: .whitespacesAndNewlines), url: address)
        if draft.isNew {
            servers.append(server)
        } else {
            servers = servers.map { $0.id == server.id ? server : $0 }
        }
        prefs.servers = servers
        if selectedServer == nil { selectServer(server.id) }
        serverStatus[server.id] = nil
        serverDraft = nil
    }

    func deleteServer(_ id: String) {
        servers.removeAll { $0.id == id }
        prefs.servers = servers
        serverStatus[id] = nil
        if selectedServer == nil {
            selectedServerId = servers.first?.id
            prefs.selectedServerId = selectedServerId
        }
    }

    func testServer(_ server: Server) {
        testingServers.insert(server.id)
        serverStatus[server.id] = nil
        Task {
            let result: String
            do {
                result = "Connected — " + (try await ComfyClient(address: server.url).systemInfo())
            } catch {
                result = "Failed — \(error.localizedDescription)"
            }
            testingServers.remove(server.id)
            serverStatus[server.id] = result
        }
    }

    // MARK: Workflow

    func importWorkflow(from url: URL) {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        do {
            let data = try Data(contentsOf: url)
            let wf = try Workflow.parse(data)
            let name = url.lastPathComponent
            prefs.workflowJSON = data
            prefs.workflowName = name
            prefs.imageNodeId = nil
            prefs.promptNodeId = nil
            workflow = wf
            workflowName = name
            imageNodeId = wf.defaultImageNode()
            promptNodeId = wf.defaultPromptNode()
            if prompt.isEmpty, let p = promptNodeId { prompt = wf.textOf(p) }
            errorText = nil
            message = "Imported \(name)"
        } catch {
            message = error.localizedDescription
        }
    }

    func setImageNode(_ id: String?) {
        imageNodeId = id
        prefs.imageNodeId = id ?? ""
    }

    func setPromptNode(_ id: String?) {
        promptNodeId = id
        prefs.promptNodeId = id ?? ""
    }

    func setRandomizeSeed(_ on: Bool) {
        randomizeSeed = on
        prefs.randomizeSeed = on
    }

    // MARK: Inputs

    func pickImage(_ item: PhotosPickerItem) {
        guard phase != .running else { return }
        loadingImage = true
        errorText = nil
        let maxHeight = AppModel.maxHeight
        Task {
            do {
                guard let data = try await item.loadTransferable(type: Data.self) else {
                    throw ComfyError("Couldn't load that picture.")
                }
                let prepared = try await Task.detached(priority: .userInitiated) {
                    try ImageUtils.prepare(data, maxHeight: maxHeight)
                }.value
                image = prepared
                phase = .editing
                results = []
            } catch {
                errorText = "Couldn't open that picture: \(error.localizedDescription)"
            }
            loadingImage = false
        }
    }

    // MARK: Running

    func submit() {
        guard phase != .running else { return }
        guard let server = selectedServer else { errorText = "Add a server in Settings first."; return }
        guard let wf = workflow else { errorText = "Import a workflow in Settings first."; return }
        let img = image
        let needs = needsImage
        if needs && img == nil { errorText = "Choose a picture first."; return }

        prefs.lastPrompt = prompt
        let imageNode = imageNodeId
        let promptNode = promptNodeId
        let promptText = prompt
        let randomize = randomizeSeed

        let token = UUID()
        runToken = token
        phase = .running
        runServerName = server.displayName
        status = needs ? "Uploading picture…" : "Sending…"
        progress = nil
        errorText = nil
        results = []

        runTask = Task {
            var socket: ProgressSocket?
            defer {
                socket?.close()
                if runToken == token {
                    activePromptId = nil
                    activeClient = nil
                }
            }
            do {
                let client = try ComfyClient(address: server.url)
                activeClient = client
                let clientId = UUID().uuidString

                var imageValue: String?
                if needs, let img {
                    imageValue = try await client.uploadImage(img.data, fileName: img.fileName, mime: img.mime).loadImageValue
                }

                let graph = try wf.build(imageNodeId: imageNode, imageValue: imageValue,
                                         promptNodeId: promptNode, prompt: promptText,
                                         randomizeSeeds: randomize)

                socket = ProgressSocket(client: client, clientId: clientId) { [weak self] event in
                    Task { @MainActor in self?.onProgress(token, event) }
                }

                status = "Queuing…"
                let promptId = try await client.queuePrompt(graph, clientId: clientId)
                activePromptId = promptId
                status = "Waiting in queue…"

                let outputs = try await waitForResult(client, promptId)
                if outputs.isEmpty {
                    throw ComfyError("The workflow finished but produced no images. Make sure it ends in a Save Image or Preview Image node.")
                }

                status = "Downloading result…"
                progress = nil
                var downloaded: [ResultImage] = []
                for out in outputs {
                    let data = try await client.fetchImage(out)
                    guard let ui = UIImage(data: data) else { throw ComfyError("Couldn't decode \(out.filename).") }
                    downloaded.append(ResultImage(fileName: out.filename, data: data, image: ui))
                }
                try Task.checkCancellation()

                results = downloaded
                phase = .result
                status = ""
            } catch is CancellationError {
                // cancel() already reset the screen.
            } catch {
                guard runToken == token else { return }
                phase = .editing
                status = ""
                progress = nil
                errorText = error.localizedDescription
            }
        }
    }

    private func waitForResult(_ client: ComfyClient, _ promptId: String) async throws -> [OutputImage] {
        let deadline = Date().addingTimeInterval(AppModel.timeout)
        var failures = 0
        while true {
            try await Task.sleep(for: .seconds(1))
            let h: HistoryResult?
            do {
                h = try await client.history(promptId)
                failures = 0
            } catch let e as ComfyError {
                // Ride out brief Wi-Fi drops while the server keeps working.
                failures += 1
                if failures >= 10 { throw e }
                h = nil
            }
            switch h {
            case .done(let images)?: return images
            case .failed(let msg)?: throw ComfyError(msg)
            default: break
            }
            if Date() > deadline {
                throw ComfyError("Timed out after \(Int(AppModel.timeout / 60)) minutes waiting for ComfyUI.")
            }
        }
    }

    private func onProgress(_ token: UUID, _ event: ProgressEvent) {
        guard runToken == token, phase == .running, event.promptId == activePromptId else { return }
        switch event {
        case .progress(_, let value, let max):
            progress = max > 0 ? Double(value) / Double(max) : nil
        case .executing(_, let nodeId):
            guard let nodeId else { return }
            status = "Running \(workflow?.title(nodeId) ?? "node \(nodeId)")…"
            progress = nil
        }
    }

    func cancel() {
        let client = activeClient
        let promptId = activePromptId
        runTask?.cancel()
        runTask = nil
        runToken = UUID()
        activePromptId = nil
        activeClient = nil
        phase = .editing
        status = ""
        progress = nil
        message = "Cancelled"
        if let client, let promptId {
            Task { await client.cancel(promptId) }
        }
    }

    /// Back to the edit screen with the same picture and prompt.
    func redo() {
        phase = .editing
        results = []
        errorText = nil
    }

    func save(_ result: ResultImage) {
        Task {
            do {
                try await ImageUtils.saveToPhotos(result.data, fileName: result.fileName)
                message = "Saved to Photos"
            } catch {
                message = "Couldn't save: \(error.localizedDescription)"
            }
        }
    }
}
