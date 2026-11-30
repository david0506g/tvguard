import SwiftUI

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

    var body: some View {
        ZStack {
            Color.tvBg.ignoresSafeArea()
            VStack(alignment: .leading, spacing: 16) {
                header
                connectionCard
                statusBar
                logCard
                footer
            }
            .padding(24)
        }
        .frame(minWidth: 720, minHeight: 560)
        .preferredColorScheme(.dark)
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

            Text("v1.0 · 内置 ADB + APK")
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
                    model.start(host: host, port: port)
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
                    model.start(host: host, port: port)
                }
        }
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
