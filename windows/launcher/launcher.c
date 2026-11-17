#define UNICODE
#define _UNICODE
#include <windows.h>
#include <stdio.h>

static void join_path(wchar_t *out, size_t cap, const wchar_t *dir, const wchar_t *file) {
    _snwprintf(out, cap, L"%s\\%s", dir, file);
    out[cap - 1] = L'\0';
}

int WINAPI WinMain(HINSTANCE hInstance, HINSTANCE hPrevInstance, LPSTR lpCmdLine, int nCmdShow) {
    wchar_t self[MAX_PATH];
    if (!GetModuleFileNameW(NULL, self, MAX_PATH)) {
        MessageBoxW(NULL, L"无法获取安装程序路径。", L"TVGuard 安装助手", MB_ICONERROR);
        return 1;
    }
    wchar_t *slash = wcsrchr(self, L'\\');
    if (!slash) {
        MessageBoxW(NULL, L"安装程序路径异常。", L"TVGuard 安装助手", MB_ICONERROR);
        return 1;
    }
    *slash = L'\0';

    wchar_t runtimeDir[MAX_PATH];
    wchar_t runtimeExe[MAX_PATH];
    join_path(runtimeDir, MAX_PATH, self, L"runtime");
    join_path(runtimeExe, MAX_PATH, runtimeDir, L"TVGuardRuntime.exe");

    DWORD attrs = GetFileAttributesW(runtimeExe);
    if (attrs == INVALID_FILE_ATTRIBUTES) {
        MessageBoxW(NULL,
            L"找不到 runtime\\TVGuardRuntime.exe。\n\n请确认整个文件夹已完整解压，不要只复制安装器。",
            L"TVGuard 安装助手", MB_ICONERROR);
        return 1;
    }

    wchar_t cmd[32768];
    _snwprintf(cmd, 32768, L"\"%s\" --no-sandbox", runtimeExe);
    cmd[32767] = L'\0';

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));

    if (!SetCurrentDirectoryW(runtimeDir)) {
        MessageBoxW(NULL, L"无法进入 runtime 目录。", L"TVGuard 安装助手", MB_ICONERROR);
        return 1;
    }

    if (!CreateProcessW(runtimeExe, cmd, NULL, NULL, FALSE, 0, NULL, runtimeDir, &si, &pi)) {
        wchar_t msg[512];
        _snwprintf(msg, 512, L"无法启动 TVGuardRuntime.exe。\n\n错误码：%lu", GetLastError());
        msg[511] = L'\0';
        MessageBoxW(NULL, msg, L"TVGuard 安装助手", MB_ICONERROR);
        return 1;
    }

    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return 0;
}
