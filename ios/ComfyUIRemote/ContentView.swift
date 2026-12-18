import PhotosUI
import SwiftUI

struct ContentView: View {
    @Environment(AppModel.self) private var model
    @State private var pickerItem: PhotosPickerItem?
    @FocusState private var promptFocused: Bool

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    switch model.phase {
                    case .editing: editContent
                    case .running: runningContent
                    case .result: resultContent
                    }
                }
                .padding()
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("ComfyUI Remote")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        model.showSettings = true
                    } label: {
                        Image(systemName: "gearshape")
                    }
                    .accessibilityLabel("Settings")
                    .disabled(model.phase == .running)
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { promptFocused = false }
                }
            }
        }
        .sheet(isPresented: $model.showSettings) {
            SettingsView()
        }
        .onChange(of: pickerItem) { _, item in
            guard let item else { return }
            model.pickImage(item)
            pickerItem = nil
        }
        .toast()
    }

    // MARK: Editing

    @ViewBuilder
    private var editContent: some View {
        if model.servers.isEmpty || model.workflow == nil {
            setupCard
        }
        if !model.servers.isEmpty {
            serverPicker
        }
        if model.workflow == nil || model.needsImage {
            imagePicker
        }

        TextField("Prompt", text: Binding(get: { model.prompt }, set: { model.prompt = $0 }), axis: .vertical)
            .lineLimit(3...10)
            .focused($promptFocused)
            .padding(12)
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(.secondarySystemBackground)))
            .disabled(model.workflow != nil && model.promptNodeId == nil)

        if let wf = model.workflow {
            let node = model.promptNodeId.flatMap { id in wf.nodes.first { $0.id == id }?.label }
            Button {
                model.showSettings = true
            } label: {
                Text(node.map { "Goes into \($0) · change in Settings" }
                     ?? "Prompt isn't sent — choose a prompt node in Settings")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.leading)
            }
            .buttonStyle(.plain)
            .padding(.top, -8)
        }

        if let error = model.errorText {
            errorCard(error)
        }

        Button {
            promptFocused = false
            model.submit()
        } label: {
            Label("Submit", systemImage: "paperplane.fill")
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.borderedProminent)
        .controlSize(.large)
        .disabled(!model.canSubmit)
    }

    private var serverPicker: some View {
        HStack {
            Text("Server")
                .foregroundStyle(.secondary)
            Spacer()
            Picker("Server", selection: Binding(
                get: { model.selectedServerId ?? "" },
                set: { model.selectServer($0) }
            )) {
                ForEach(model.servers) { server in
                    Text(server.displayName).tag(server.id)
                }
            }
            .pickerStyle(.menu)
        }
        .padding(.leading, 12)
        .padding(.vertical, 4)
        .background(RoundedRectangle(cornerRadius: 12).fill(Color(.secondarySystemBackground)))
    }

    private var imagePicker: some View {
        PhotosPicker(selection: $pickerItem, matching: .images) {
            ZStack {
                if let img = model.image {
                    VStack(spacing: 0) {
                        Image(uiImage: img.preview)
                            .resizable()
                            .scaledToFit()
                            .frame(maxWidth: .infinity, maxHeight: 420)
                        HStack {
                            Text("\(img.width) × \(img.height)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Spacer()
                            Text("Tap to change")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.tint)
                        }
                        .padding(10)
                    }
                } else {
                    VStack(spacing: 8) {
                        Image(systemName: "photo.badge.plus")
                            .font(.system(size: 40))
                        Text("Tap to choose a picture")
                    }
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 220)
                }
                if model.loadingImage {
                    ProgressView()
                }
            }
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(.secondarySystemBackground)))
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
    }

    private var setupCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(setupText)
            Button("Open Settings") { model.showSettings = true }
                .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(Color.accentColor.opacity(0.12)))
    }

    private var setupText: String {
        switch (model.servers.isEmpty, model.workflow == nil) {
        case (true, true): return "Add your ComfyUI server and import a workflow to get started."
        case (true, false): return "Add your ComfyUI server to get started."
        default: return "Import a workflow (API format) to get started."
        }
    }

    private func errorCard(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
            Text(text)
                .textSelection(.enabled)
        }
        .foregroundStyle(.red)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(Color.red.opacity(0.1)))
    }

    // MARK: Running

    @ViewBuilder
    private var runningContent: some View {
        if let img = model.image, model.needsImage {
            Image(uiImage: img.preview)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: .infinity, maxHeight: 300)
                .opacity(0.5)
        }
        Text(model.status.isEmpty ? "Working…" : model.status)
            .font(.headline)
        Text("on \(model.runServerName)")
            .font(.caption)
            .foregroundStyle(.secondary)
        if let p = model.progress {
            ProgressView(value: p)
        } else {
            ProgressView()
                .frame(maxWidth: .infinity)
        }
        Button(role: .cancel) {
            model.cancel()
        } label: {
            Label("Cancel", systemImage: "xmark")
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
    }

    // MARK: Result

    @ViewBuilder
    private var resultContent: some View {
        ForEach(model.results) { r in
            VStack(spacing: 0) {
                Image(uiImage: r.image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity)
                HStack {
                    Text("\(r.fileName) · \(Int(r.image.size.width)) × \(Int(r.image.size.height))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer()
                    ShareLink(item: Image(uiImage: r.image),
                              preview: SharePreview(r.fileName, image: Image(uiImage: r.image))) {
                        Image(systemName: "square.and.arrow.up")
                    }
                    Button("Save") { model.save(r) }
                        .padding(.leading, 8)
                }
                .padding(10)
            }
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(.secondarySystemBackground)))
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }

        if !model.prompt.isEmpty {
            Text("Prompt: \(model.prompt)")
                .font(.caption)
                .foregroundStyle(.secondary)
        }

        if model.servers.count > 1 {
            serverPicker
        }

        HStack(spacing: 12) {
            Button {
                model.redo()
            } label: {
                Label("Redo", systemImage: "pencil")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)

            Button {
                model.submit()
            } label: {
                Label("Run Again", systemImage: "arrow.clockwise")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!model.canSubmit)
        }
        .controlSize(.large)
    }
}
