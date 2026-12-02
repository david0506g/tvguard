import SwiftUI
import AppKit

extension Color {
    static let tvBg = Color(red: 7.0 / 255.0, green: 17.0 / 255.0, blue: 31.0 / 255.0)
    static let tvCard = Color(red: 13.0 / 255.0, green: 30.0 / 255.0, blue: 48.0 / 255.0)
    static let tvAccent = Color(red: 250.0 / 255.0, green: 184.0 / 255.0, blue: 66.0 / 255.0)
    static let tvMuted = Color(red: 145.0 / 255.0, green: 163.0 / 255.0, blue: 183.0 / 255.0)
    static let tvStroke = Color.white.opacity(0.08)
}

struct ContentView: View {
    @StateObject private var model = InstallerModel()
    @State private var host = ""
    @State private var port = "5555"
    @State private var selectedAPK: URL?
    @State private var optNotifications = true
    @State private var optCamera = true
    @State private var optBattery = true
    @State private var optOverlay = true
    @State private var optSecureSettings = true
    @State private var optNotificationListener = true
    @State private var optAccessibility = true

    var body: some View {
        ZStack {
            Color.tvBg.ignoresSafeArea()
            VStack(alignment: .leading, spacing: 16) {
                header
                connectionCard
                sourceOptionsCard
                statusBar
                logCard
                footer
            }
            .padding(24)
        }
        .frame(minWidth: 760, minHeight: 860)
        .preferredColorScheme(.dark)
        .onAppear { model.refreshLatest() }
    }

    private var header: some View {
        HStack(spacing: 14) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(Color.tvAccent.opacity(0.14))
                Image(systemName: "tv")
                    .font(.system(size: 23, weight: .semibold))
                    .foregroundColor(.tvAccent)
            }
            .frame(width: 48, height: 48)
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(Color.tvAccent.opacity(0.35))
            )

            VStack(alignment: .leading, spacing: 3) {
                Text("TVGuard 安装助手")
                    .font(.system(size: 22, weight: .bold))
                    .foregroundColor(.white)
                Text("护苗屏锁 · 通过 ADB 为小米电视安装并授权")
                    .font(.system(size: 12.5))
                    .foregroundColor(.tvMuted)
            }

            Spacer()

            Text("v1.1 · 在线检查 / 本地 APK / 可选权限")
                .font(.system(size: 11, design: .monospaced))
                .foregroundColor(.tvMuted)
        }
    }

    private var connectionCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("连接电视")
                .font(.system(size: 12, weight: .semibold))
                .foregroundColor(.tvMuted)

            HStack(alignment: .bottom, spacing: 12) {
                labeledField("电视 IP", placeholder: "192.168.1.100", text: $host)
                    .frame(maxWidth: .infinity)
                labeledField("端口", placeholder: "5555", text: $port)
                    .frame(width: 96)

                Button(action: {
                    startInstall()
                }) {
                    HStack(spacing: 8) {
                        Image(systemName: model.running ? "hourglass" : "bolt.fill")
                        Text(model.running ? "安装中…" : "连接并安装")
                    }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(model.running)
                .opacity(model.running ? 0.55 : 1)
            }

            HStack(spacing: 6) {
                Image(systemName: "info.circle")
                    .font(.system(size: 11))
                Text("电视和电脑需在同一 Wi-Fi；电视需开启「开发者选项 → ADB 网络调试」。")
                    .font(.system(size: 11.5))
            }
            .foregroundColor(.tvMuted)
        }
        .padding(16)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(Color.tvCard)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Color.tvStroke)
        )
    }

    private func labeledField(_ title: String, placeholder: String, text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.system(size: 11, weight: .medium))
                .foregroundColor(.tvMuted)
            TextField(placeholder, text: text)
                .textFieldStyle(.plain)
                .font(.system(size: 14, design: .monospaced))
                .foregroundColor(.white)
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
                .background(
                    RoundedRectangle(cornerRadius: 8)
                        .fill(Color.black.opacity(0.25))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(Color.tvStroke)
                )
                .onSubmit {
                    startInstall()
                }
        }
    }

    private var sourceOptionsCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("安装包与权限")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(.tvMuted)
                Spacer()
                Text(model.latestMessage)
                    .font(.system(size: 11.5))
                    .foregroundColor(.tvMuted)
                    .lineLimit(1)
                Button(model.checkingLatest ? "检查中…" : "检查最新版") {
                    model.refreshLatest()
                }
                .buttonStyle(.plain)
                .font(.system(size: 11.5))
                .foregroundColor(.tvAccent)
                .disabled(model.checkingLatest || model.running)
            }

            HStack(spacing: 10) {
                Button("选择本地 APK") { chooseAPK() }
                    .buttonStyle(.bordered)
                    .disabled(model.running)
                Text(selectedAPK?.lastPathComponent ?? "未选择：安装时自动检查最新版，失败则用内置 APK")
                    .font(.system(size: 11.5))
                    .foregroundColor(.tvMuted)
                    .lineLimit(1)
                    .truncationMode(.middle)
                if selectedAPK != nil {
                    Button("清除") { selectedAPK = nil }
                        .buttonStyle(.plain)
                        .font(.system(size: 11.5))
                        .foregroundColor(.tvAccent)
                        .disabled(model.running)
                }
            }

            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], alignment: .leading, spacing: 7) {
                optionToggle("通知权限", isOn: $optNotifications)
                optionToggle("相机（人脸）", isOn: $optCamera)
                optionToggle("电池 / 后台保活", isOn: $optBattery)
                optionToggle("悬浮窗 / 受限设置", isOn: $optOverlay)
                optionToggle("WRITE_SECURE_SETTINGS", isOn: $optSecureSettings)
                optionToggle("通知监听（快速复活）", isOn: $optNotificationListener)
                optionToggle("无障碍（防逃逸看护）", isOn: $optAccessibility)
            }
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(Color.tvCard)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Color.tvStroke)
        )
    }

    private func optionToggle(_ title: String, isOn: Binding<Bool>) -> some View {
        Toggle(title, isOn: isOn)
            .toggleStyle(.checkbox)
            .font(.system(size: 12))
            .foregroundColor(.white.opacity(0.86))
            .disabled(model.running)
    }

    private func chooseAPK() {
        let panel = NSOpenPanel()
        panel.title = "选择 TVGuard APK"
        panel.allowedFileTypes = ["apk"]
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        if panel.runModal() == .OK {
            selectedAPK = panel.url
        }
    }

    private func startInstall() {
        let options = InstallOptions(
            notifications: optNotifications,
            camera: optCamera,
            battery: optBattery,
            overlay: optOverlay,
            secureSettings: optSecureSettings,
            notificationListener: optNotificationListener,
            accessibility: optAccessibility
        )
        model.start(host: host, port: port, options: options, localAPK: selectedAPK)
    }

    private var statusBar: some View {
        HStack(spacing: 10) {
            Circle()
                .fill(statusColor)
                .frame(width: 8, height: 8)
            Text(model.status)
                .font(.system(size: 12.5, weight: .medium))
                .foregroundColor(.white.opacity(0.88))
            Spacer()
            if model.running {
                ProgressView()
                    .controlSize(.small)
                    .scaleEffect(0.7)
                Button("取消") {
                    model.cancel()
                }
                .buttonStyle(.plain)
                .font(.system(size: 12))
                .foregroundColor(.tvAccent)
            }
        }
        .padding(.horizontal, 4)
    }

    private var logCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("安装日志")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(.tvMuted)
                Spacer()
                Button("清空") {
                    model.clearLog()
                }
                .buttonStyle(.plain)
                .font(.system(size: 11.5))
                .foregroundColor(.tvMuted)
            }

            ScrollViewReader { proxy in
                ScrollView {
                    Text(model.log.isEmpty ? "等待开始…" : model.log)
                        .font(.system(size: 11.5, design: .monospaced))
                        .foregroundColor(model.log.isEmpty ? .tvMuted : Color.white.opacity(0.86))
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                        .id("log")
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(
                    RoundedRectangle(cornerRadius: 10)
                        .fill(Color.black.opacity(0.30))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(Color.tvStroke)
                )
                .onChange(of: model.log) { _ in
                    withAnimation(.easeOut(duration: 0.12)) {
                        proxy.scrollTo("log", anchor: .bottom)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var footer: some View {
        HStack {
            Text("首次连接时，请在电视屏幕上用遥控器点击「允许」。")
                .font(.system(size: 11.5))
                .foregroundColor(.tvMuted)
            Spacer()
            Text("护苗屏锁 · com.muyang.tvguard")
                .font(.system(size: 10.5, design: .monospaced))
                .foregroundColor(.tvMuted.opacity(0.7))
        }
    }

    private var statusColor: Color {
        if model.running { return .tvAccent }
        switch model.status {
        case "完成": return Color(red: 0.35, green: 0.85, blue: 0.55)
        case "失败": return Color(red: 0.95, green: 0.40, blue: 0.40)
        case "已取消": return .tvMuted
        default: return .tvMuted
        }
    }
}

struct PrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13.5, weight: .semibold))
            .foregroundColor(Color(red: 0.05, green: 0.09, blue: 0.12))
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(
                RoundedRectangle(cornerRadius: 9)
                    .fill(Color.tvAccent.opacity(configuration.isPressed ? 0.75 : 1))
            )
    }
}
