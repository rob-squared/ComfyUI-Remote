import SwiftUI
import UniformTypeIdentifiers

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var importing = false

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            Form {
                Section {
                    if model.servers.isEmpty {
                        Text("No servers yet.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(model.servers) { server in
                        ServerRow(server: server)
                    }
                    Button {
                        model.startAddServer()
                    } label: {
                        Label("Add Server", systemImage: "plus")
                    }
                } header: {
                    Text("Servers")
                } footer: {
                    Text("Tap a server to use it; swipe left to edit or delete. Start ComfyUI with --listen so other devices can reach it. The address is usually your computer's IP and port 8188, e.g. 192.168.1.50:8188.")
                }

                Section {
                    LabeledContent("Workflow", value: model.workflowName ?? "None")
                    Button(model.workflow == nil ? "Import Workflow…" : "Replace Workflow…") {
                        importing = true
                    }
                    if let wf = model.workflow {
                        Picker("Picture goes into", selection: Binding(
                            get: { model.imageNodeId },
                            set: { model.setImageNode($0) }
                        )) {
                            Text("No picture (text-to-image)").tag(String?.none)
                            ForEach(wf.imageNodes) { node in
                                Text(node.label).tag(String?.some(node.id))
                            }
                        }
                        Picker("Prompt goes into", selection: Binding(
                            get: { model.promptNodeId },
                            set: { model.setPromptNode($0) }
                        )) {
                            Text("Don't change the prompt").tag(String?.none)
                            ForEach(wf.textNodes) { node in
                                Text(node.label).tag(String?.some(node.id))
                            }
                        }
                        Toggle("Random seed each run", isOn: Binding(
                            get: { model.randomizeSeed },
                            set: { model.setRandomizeSeed($0) }
                        ))
                    }
                } header: {
                    Text("Workflow")
                } footer: {
                    Text("In ComfyUI, open your workflow and choose Workflow → Export (API), then import that .json file here. The same workflow is used for every server. Pictures are resized to at most \(AppModel.maxHeight) px tall before upload.")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .plainText, .data]) { result in
                switch result {
                case .success(let url): model.importWorkflow(from: url)
                case .failure(let error): model.message = error.localizedDescription
                }
            }
            .sheet(item: $model.serverDraft) { draft in
                ServerEditor(draft: draft)
            }
        }
        .toast()
    }
}

private struct ServerRow: View {
    @Environment(AppModel.self) private var model
    let server: Server

    var body: some View {
        let selected = server.id == model.selectedServerId
        let status = model.serverStatus[server.id]
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                .foregroundStyle(selected ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.secondary))
                .padding(.top, 2)
            VStack(alignment: .leading, spacing: 2) {
                Text(server.displayName)
                if !server.name.isEmpty {
                    Text(server.url)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if let status {
                    Text(status)
                        .font(.caption)
                        .foregroundStyle(status.hasPrefix("Connected") ? Color.green : Color.red)
                }
            }
            Spacer()
            if model.testingServers.contains(server.id) {
                ProgressView()
            } else {
                Button("Test") { model.testServer(server) }
                    .buttonStyle(.borderless)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { model.selectServer(server.id) }
        .swipeActions {
            Button(role: .destructive) {
                model.deleteServer(server.id)
            } label: {
                Label("Delete", systemImage: "trash")
            }
            Button {
                model.startEditServer(server)
            } label: {
                Label("Edit", systemImage: "pencil")
            }
            .tint(.orange)
        }
        .contextMenu {
            Button {
                model.startEditServer(server)
            } label: {
                Label("Edit", systemImage: "pencil")
            }
            Button(role: .destructive) {
                model.deleteServer(server.id)
            } label: {
                Label("Delete", systemImage: "trash")
            }
        }
    }
}

private struct ServerEditor: View {
    @Environment(AppModel.self) private var model
    let draft: ServerDraft
    @State private var name: String
    @State private var url: String

    init(draft: ServerDraft) {
        self.draft = draft
        _name = State(initialValue: draft.name)
        _url = State(initialValue: draft.url)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name (optional)", text: $name, prompt: Text("Mac Studio"))
                    TextField("Address", text: $url, prompt: Text("192.168.1.50:8188"))
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } footer: {
                    Text("Use https:// if the server is behind a reverse proxy.")
                }
            }
            .navigationTitle(draft.isNew ? "Add Server" : "Edit Server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.serverDraft = nil }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { model.saveServer(draft: draft, name: name, url: url) }
                        .disabled(url.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .toast()
    }
}
