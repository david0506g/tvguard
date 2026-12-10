#define UNICODE
#define _UNICODE
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <commctrl.h>
#include <commdlg.h>
#include <winhttp.h>
#include <urlmon.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <wchar.h>
#include <string.h>

#define APP_TITLE L"护苗屏锁安装助手"
#define ID_IP 1001
#define ID_PORT 1002
#define ID_INSTALL 1003
#define ID_LOG 1004
#define ID_STATUS 1005
#define ID_PICK_APK 1006
#define ID_OPT_NOTIFY 1101
#define ID_OPT_CAMERA 1102
#define ID_OPT_BATTERY 1103
#define ID_OPT_OVERLAY 1104
#define ID_OPT_SECURE 1105
#define ID_OPT_LISTENER 1106
#define ID_OPT_ACCESS 1107
#define IDI_APP 200
#define WM_APP_LOG (WM_APP + 11)
#define WM_APP_STATUS (WM_APP + 12)
#define WM_APP_DONE (WM_APP + 13)
#define WM_APP_PROGRESS (WM_APP + 14)

static HINSTANCE g_instance;
static HWND g_hwnd, g_ip, g_port, g_install, g_log, g_status, g_logo;
static HWND g_title, g_subtitle, g_version, g_section1, g_section2, g_section3, g_section4;
static HWND g_help, g_footer, g_ip_label, g_port_label, g_log_label;
static HWND g_pick_apk, g_apk_label, g_latest_label;
static HWND g_opt_notify, g_opt_camera, g_opt_battery, g_opt_overlay, g_opt_secure, g_opt_listener, g_opt_access;
static HFONT g_font, g_title_font, g_section_font, g_small_font, g_log_font;
static HBRUSH g_bg_brush, g_card_brush, g_edit_brush;
static COLORREF g_status_color = RGB(142, 163, 184);

#define C_BG RGB(7, 17, 31)
#define C_CARD RGB(15, 34, 50)
#define C_BORDER RGB(35, 58, 79)
#define C_TEXT RGB(232, 241, 250)
#define C_MUTED RGB(142, 163, 184)
#define C_FAINT RGB(100, 125, 147)
#define C_GOLD RGB(233, 185, 107)
#define C_GREEN RGB(112, 215, 161)
#define C_RED RGB(255, 155, 139)

static HWND make_static(HWND parent, const wchar_t *text, int x, int y, int w, int h, DWORD style) {
    return CreateWindowExW(0, L"STATIC", text, WS_CHILD | WS_VISIBLE | style,
        x, y, w, h, parent, NULL, g_instance, NULL);
}

static void draw_card(HDC dc, const RECT *r) {
    HBRUSH brush = CreateSolidBrush(C_CARD);
    HPEN pen = CreatePen(PS_SOLID, 1, C_BORDER);
    HGDIOBJ old_brush = SelectObject(dc, brush);
    HGDIOBJ old_pen = SelectObject(dc, pen);
    RoundRect(dc, r->left, r->top, r->right, r->bottom, 18, 18);
    SelectObject(dc, old_brush);
    SelectObject(dc, old_pen);
    DeleteObject(brush);
    DeleteObject(pen);
}

static void draw_logo(HDC dc) {
    HBRUSH brush = CreateSolidBrush(C_GOLD);
    HPEN pen = CreatePen(PS_SOLID, 1, RGB(255, 224, 160));
    HGDIOBJ old_brush = SelectObject(dc, brush);
    HGDIOBJ old_pen = SelectObject(dc, pen);
    RoundRect(dc, 30, 26, 84, 80, 17, 17);
    SelectObject(dc, old_brush);
    SelectObject(dc, old_pen);
    DeleteObject(brush);
    DeleteObject(pen);
    SetBkMode(dc, TRANSPARENT);
    SetTextColor(dc, RGB(23, 35, 49));
    HFONT old_font = SelectObject(dc, g_title_font);
    RECT r = {30, 26, 84, 80};
    DrawTextW(dc, L"TV", -1, &r, DT_CENTER | DT_VCENTER | DT_SINGLELINE);
    SelectObject(dc, old_font);
}
static wchar_t g_runtime_dir[MAX_PATH];
static wchar_t g_adb_path[MAX_PATH];
static wchar_t g_selected_apk[MAX_PATH];
static wchar_t g_temp_dir[MAX_PATH];
static wchar_t g_ps_check[MAX_PATH];
static wchar_t g_ps_download[MAX_PATH];
static wchar_t g_ps_fallback[MAX_PATH];

typedef struct {
    wchar_t target[320];
    wchar_t local_apk[MAX_PATH];
    BOOL notify, camera, battery, overlay, secure, listener, access;
} InstallTask;

static void post_log(const wchar_t *fmt, ...) {
    wchar_t buffer[4096];
    va_list args;
    va_start(args, fmt);
    _vsnwprintf(buffer, 4096, fmt, args);
    va_end(args);
    buffer[4095] = L'\0';
    if (g_hwnd) {
        wchar_t *copy = _wcsdup(buffer);
        if (copy) PostMessageW(g_hwnd, WM_APP_LOG, 0, (LPARAM)copy);
    }
}

static void post_status(int id) {
    if (g_hwnd) PostMessageW(g_hwnd, WM_APP_STATUS, id, 0);
}

static void post_progress(int percent) {
    if (g_hwnd) PostMessageW(g_hwnd, WM_APP_PROGRESS, (WPARAM)percent, 0);
}

static void join_path(wchar_t *out, size_t cap, const wchar_t *dir, const wchar_t *file) {
    _snwprintf(out, cap, L"%s\\%s", dir, file);
    out[cap - 1] = L'\0';
}

static BOOL file_exists(const wchar_t *path) {
    DWORD attr = GetFileAttributesW(path);
    return attr != INVALID_FILE_ATTRIBUTES && !(attr & FILE_ATTRIBUTE_DIRECTORY);
}

static BOOL valid_host(const wchar_t *value) {
    if (!value || !*value) return FALSE;
    for (const wchar_t *p = value; *p; ++p) {
        if (!(iswalnum(*p) || *p == L'.' || *p == L'-' || *p == L':')) return FALSE;
    }
    return TRUE;
}

static BOOL build_target(wchar_t *out, size_t cap) {
    wchar_t ip[256];
    wchar_t port[32];
    GetWindowTextW(g_ip, ip, 256);
    GetWindowTextW(g_port, port, 32);
    if (!valid_host(ip)) return FALSE;
    if (wcschr(ip, L':')) {
        _snwprintf(out, cap, L"%s", ip);
    } else {
        if (!*port) wcscpy(port, L"5555");
        _snwprintf(out, cap, L"%s:%s", ip, port);
    }
    out[cap - 1] = L'\0';
    return wcslen(out) > 3;
}

static int run_adb(const wchar_t *args, wchar_t *output, size_t cap) {
    if (output && cap) output[0] = L'\0';
    if (!file_exists(g_adb_path)) {
        post_log(L"找不到内置 adb.exe：%s", g_adb_path);
        return -1;
    }
    wchar_t command[32768];
    _snwprintf(command, 32768, L"\"%s\" %s", g_adb_path, args);
    command[32767] = L'\0';

    SECURITY_ATTRIBUTES sa;
    ZeroMemory(&sa, sizeof(sa));
    sa.nLength = sizeof(sa);
    sa.bInheritHandle = TRUE;
    HANDLE read_pipe = NULL, write_pipe = NULL;
    if (!CreatePipe(&read_pipe, &write_pipe, &sa, 0)) return -1;
    SetHandleInformation(read_pipe, HANDLE_FLAG_INHERIT, 0);

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESTDHANDLES;
    si.hStdOutput = write_pipe;
    si.hStdError = write_pipe;
    si.hStdInput = NULL;
    ZeroMemory(&pi, sizeof(pi));

    wchar_t *cmdline = _wcsdup(command);
    BOOL ok = CreateProcessW(NULL, cmdline, NULL, NULL, TRUE,
        CREATE_NO_WINDOW, NULL, g_runtime_dir, &si, &pi);
    free(cmdline);
    CloseHandle(write_pipe);
    if (!ok) {
        CloseHandle(read_pipe);
        post_log(L"启动 adb 失败，错误码 %lu", GetLastError());
        return -1;
    }

    if (output && cap) {
        DWORD total = 0;
        char chunk[4096];
        DWORD read = 0;
        while (ReadFile(read_pipe, chunk, sizeof(chunk) - 1, &read, NULL) && read > 0) {
            chunk[read] = 0;
            int wide_len = MultiByteToWideChar(CP_UTF8, 0, chunk, (int)read, NULL, 0);
            if (wide_len > 0 && total + wide_len < cap) {
                MultiByteToWideChar(CP_UTF8, 0, chunk, (int)read,
                    output + total, (int)(cap - total - 1));
                total += wide_len;
                output[total] = L'\0';
            }
        }
    }
    WaitForSingleObject(pi.hProcess, 180000);
    DWORD exit_code = 1;
    GetExitCodeProcess(pi.hProcess, &exit_code);
    CloseHandle(read_pipe);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return (int)exit_code;
}

static BOOL device_ready(const wchar_t *devices, const wchar_t *target, BOOL *unauthorized) {
    if (unauthorized) *unauthorized = FALSE;
    wchar_t *copy = _wcsdup(devices ? devices : L"");
    if (!copy) return FALSE;
    wchar_t *ctx = NULL;
    wchar_t *line = wcstok(copy, L"\r\n", &ctx);
    BOOL ready = FALSE;
    while (line) {
        if (wcsncmp(line, target, wcslen(target)) == 0) {
            if (wcsstr(line, L"\tdevice")) ready = TRUE;
            if (wcsstr(line, L"\tunauthorized") && unauthorized) *unauthorized = TRUE;
        }
        line = wcstok(NULL, L"\r\n", &ctx);
    }
    free(copy);
    return ready;
}


static const char *PS_CHECK =
    "$ErrorActionPreference='Stop'\r\n"
    "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12\r\n"
    "$r=(Invoke-WebRequest -UseBasicParsing -Uri 'https://gitee.com/api/v5/repos/david0506/tvguard/releases?per_page=10').Content | ConvertFrom-Json\r\n"
    "$rel=$r | Where-Object { -not $_.prerelease } | Sort-Object { try { [version]($_.tag_name.TrimStart('v')) } catch { [version]'0.0.0' } } -Descending | Select-Object -First 1\r\n"
    "if (-not $rel) { exit 1 }\r\n"
    "$apk=$rel.assets | Where-Object { $_.name -like '*.apk' } | Select-Object -First 1\r\n"
    "$sha=$rel.assets | Where-Object { $_.name -like '*.sha256' } | Select-Object -First 1\r\n"
    "if (-not $apk -or -not $sha) { exit 2 }\r\n"
    "Write-Output ($rel.tag_name + '|' + $apk.browser_download_url + '|' + $sha.browser_download_url)\r\n";

static const char *PS_VERIFY =
    "param([string]$ShaUrl,[string]$OutFile)\r\n"
    "$ErrorActionPreference='Stop'\r\n"
    "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12\r\n"
    "$sha=(Invoke-WebRequest -UseBasicParsing -Uri $ShaUrl).Content\r\n"
    "if ($sha -is [byte[]]) { $sha=[Text.Encoding]::UTF8.GetString($sha) }\r\n"
    "$sha=$sha.Trim([char]0xFEFF,[char]0x20,[char]0x0D,[char]0x0A)\r\n"
    "$expected=($sha -split '\\s+')[0].ToLower()\r\n"
    "$actual=(Get-FileHash -Algorithm SHA256 -Path $OutFile).Hash.ToLower()\r\n"
    "if ($actual -ne $expected) { Remove-Item $OutFile; exit 2 }\r\n";

static const char *PS_FALLBACK =
    "param([string]$ApkUrl,[string]$ShaUrl,[string]$OutFile)\r\n"
    "$ErrorActionPreference='Stop'\r\n"
    "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12\r\n"
    "$ua='Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36'\r\n"
    "Invoke-WebRequest -UseBasicParsing -MaximumRedirection 10 -UserAgent $ua -Uri $ApkUrl -OutFile $OutFile\r\n"
    "$sha=(Invoke-WebRequest -UseBasicParsing -MaximumRedirection 10 -UserAgent $ua -Uri $ShaUrl).Content\r\n"
    "if ($sha -is [byte[]]) { $sha=[Text.Encoding]::UTF8.GetString($sha) }\r\n"
    "$sha=$sha.Trim([char]0xFEFF,[char]0x20,[char]0x0D,[char]0x0A)\r\n"
    "$expected=($sha -split '\\s+')[0].ToLower()\r\n"
    "$actual=(Get-FileHash -Algorithm SHA256 -Path $OutFile).Hash.ToLower()\r\n"
    "if ($actual -ne $expected) { Remove-Item $OutFile; exit 2 }\r\n";

static BOOL write_ascii_file(const wchar_t *path, const char *content) {
    HANDLE f = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
        FILE_ATTRIBUTE_NORMAL, NULL);
    if (f == INVALID_HANDLE_VALUE) return FALSE;
    DWORD written = 0;
    BOOL ok = WriteFile(f, content, (DWORD)strlen(content), &written, NULL);
    CloseHandle(f);
    return ok && written == (DWORD)strlen(content);
}

static BOOL prepare_scripts(void) {
    wchar_t temp[MAX_PATH];
    DWORD n = GetTempPathW(MAX_PATH, temp);
    if (!n || n >= MAX_PATH) return FALSE;
    join_path(g_temp_dir, MAX_PATH, temp, L"TVGuard");
    CreateDirectoryW(g_temp_dir, NULL);
    join_path(g_ps_check, MAX_PATH, g_temp_dir, L"check-latest.ps1");
    join_path(g_ps_download, MAX_PATH, g_temp_dir, L"verify-apk.ps1");
    join_path(g_ps_fallback, MAX_PATH, g_temp_dir, L"fallback-apk.ps1");
    return write_ascii_file(g_ps_check, PS_CHECK)
        && write_ascii_file(g_ps_download, PS_VERIFY)
        && write_ascii_file(g_ps_fallback, PS_FALLBACK);
}

static int run_process_capture(const wchar_t *cmdline, const wchar_t *cwd,
                               wchar_t *output, size_t cap) {
    if (output && cap) output[0] = L'\0';
    SECURITY_ATTRIBUTES sa;
    ZeroMemory(&sa, sizeof(sa));
    sa.nLength = sizeof(sa);
    sa.bInheritHandle = TRUE;
    HANDLE read_pipe = NULL, write_pipe = NULL;
    if (!CreatePipe(&read_pipe, &write_pipe, &sa, 0)) return -1;
    SetHandleInformation(read_pipe, HANDLE_FLAG_INHERIT, 0);

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESTDHANDLES;
    si.hStdOutput = write_pipe;
    si.hStdError = write_pipe;
    si.hStdInput = NULL;
    ZeroMemory(&pi, sizeof(pi));

    wchar_t *copy = _wcsdup(cmdline);
    BOOL ok = CreateProcessW(NULL, copy, NULL, NULL, TRUE,
        CREATE_NO_WINDOW, NULL, cwd, &si, &pi);
    free(copy);
    CloseHandle(write_pipe);
    if (!ok) {
        CloseHandle(read_pipe);
        return -1;
    }

    DWORD total = 0;
    char chunk[4096];
    DWORD read = 0;
    while (ReadFile(read_pipe, chunk, sizeof(chunk) - 1, &read, NULL) && read > 0) {
        chunk[read] = 0;
        int wide_len = MultiByteToWideChar(CP_UTF8, 0, chunk, (int)read, NULL, 0);
        if (wide_len > 0 && total + wide_len < cap) {
            MultiByteToWideChar(CP_UTF8, 0, chunk, (int)read,
                output + total, (int)(cap - total - 1));
            total += wide_len;
            output[total] = L'\0';
        }
    }
    WaitForSingleObject(pi.hProcess, 300000);
    DWORD exit_code = 1;
    GetExitCodeProcess(pi.hProcess, &exit_code);
    CloseHandle(read_pipe);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return (int)exit_code;
}

static int run_powershell(const wchar_t *script, const wchar_t *args,
                          wchar_t *output, size_t cap) {
    wchar_t ps[MAX_PATH];
    wchar_t cmd[32768];
    wchar_t root[MAX_PATH];
    DWORD n = GetEnvironmentVariableW(L"SystemRoot", root, MAX_PATH);
    if (n && n < MAX_PATH) {
        _snwprintf(ps, MAX_PATH, L"%s\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", root);
        ps[MAX_PATH - 1] = L'\0';
    } else {
        wcscpy(ps, L"powershell.exe");
    }
    _snwprintf(cmd, 32768, L"\"%s\" -NoProfile -ExecutionPolicy Bypass -File \"%s\" %s",
        ps, script, args ? args : L"");
    cmd[32767] = L'\0';
    return run_process_capture(cmd, NULL, output, cap);
}

static int version_compare(const wchar_t *a, const wchar_t *b) {
    const wchar_t *pa = a;
    const wchar_t *pb = b;
    if (pa && (*pa == L'v' || *pa == L'V')) pa++;
    if (pb && (*pb == L'v' || *pb == L'V')) pb++;
    for (int i = 0; i < 8; ++i) {
        wchar_t *ea = NULL;
        wchar_t *eb = NULL;
        long va = pa ? wcstol(pa, &ea, 10) : 0;
        long vb = pb ? wcstol(pb, &eb, 10) : 0;
        if (va != vb) return va > vb ? 1 : -1;
        pa = (ea && *ea == L'.') ? ea + 1 : NULL;
        pb = (eb && *eb == L'.') ? eb + 1 : NULL;
    }
    return 0;
}

static BOOL download_http(const wchar_t *url, const wchar_t *dest) {
    URL_COMPONENTS uc;
    ZeroMemory(&uc, sizeof(uc));
    uc.dwStructSize = sizeof(uc);
    uc.dwHostNameLength = (DWORD)-1;
    uc.dwUrlPathLength = (DWORD)-1;
    uc.dwExtraInfoLength = (DWORD)-1;
    if (!WinHttpCrackUrl(url, 0, 0, &uc)) {
        post_log(L"下载地址解析失败。");
        return FALSE;
    }
#ifndef WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY
#define WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY 4
#endif
    HINTERNET session = WinHttpOpen(L"TVGuardInstaller/1.6",
        WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
        WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (!session) {
        session = WinHttpOpen(L"TVGuardInstaller/1.6",
            WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
            WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    }
    if (!session) {
        post_log(L"无法初始化 WinHTTP。");
        return FALSE;
    }
    HINTERNET connect = WinHttpConnect(session, uc.lpszHostName, uc.nPort, 0);
    if (!connect) {
        WinHttpCloseHandle(session);
        post_log(L"无法连接下载服务器。");
        return FALSE;
    }
    DWORD flags = uc.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0;
    const wchar_t *path = (uc.lpszUrlPath && *uc.lpszUrlPath) ? uc.lpszUrlPath : L"/";
    HINTERNET request = WinHttpOpenRequest(connect, L"GET", path, NULL,
        WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES, flags);
    if (!request) {
        WinHttpCloseHandle(connect);
        WinHttpCloseHandle(session);
        post_log(L"无法创建下载请求。");
        return FALSE;
    }
    DWORD redirect = WINHTTP_OPTION_REDIRECT_POLICY_ALWAYS;
    WinHttpSetOption(request, WINHTTP_OPTION_REDIRECT_POLICY, &redirect, sizeof(redirect));
    const wchar_t *ua = L"Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        L"AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    WinHttpAddRequestHeaders(request, ua, -1, WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);
    WinHttpAddRequestHeaders(request, L"Accept: application/octet-stream,*/*", -1,
        WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);
    WinHttpAddRequestHeaders(request,
        L"Referer: https://gitee.com/david0506/tvguard/releases", -1,
        WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);
    BOOL ok = WinHttpSendRequest(request, WINHTTP_NO_ADDITIONAL_HEADERS, 0,
        WINHTTP_NO_REQUEST_DATA, 0, 0, 0)
        && WinHttpReceiveResponse(request, NULL);
    DWORD status = 0;
    DWORD status_size = sizeof(status);
    if (ok) {
        ok = WinHttpQueryHeaders(request,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            WINHTTP_HEADER_NAME_BY_INDEX, &status, &status_size, WINHTTP_NO_HEADER_INDEX)
            && status == 200;
    }
    if (!ok) {
        post_log(L"下载失败：HTTP %lu", (unsigned long)status);
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        WinHttpCloseHandle(session);
        return FALSE;
    }
    DWORD total = 0;
    DWORD total_size = sizeof(total);
    WinHttpQueryHeaders(request, WINHTTP_QUERY_CONTENT_LENGTH | WINHTTP_QUERY_FLAG_NUMBER,
        WINHTTP_HEADER_NAME_BY_INDEX, &total, &total_size, WINHTTP_NO_HEADER_INDEX);

    HANDLE file = CreateFileW(dest, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
        FILE_ATTRIBUTE_NORMAL, NULL);
    if (file == INVALID_HANDLE_VALUE) {
        post_log(L"无法写入 APK 临时文件。");
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        WinHttpCloseHandle(session);
        return FALSE;
    }

    BYTE buffer[65536];
    unsigned long long received = 0;
    int lastPercent = -1;
    int lastLoggedPercent = -1;
    while (ok) {
        DWORD available = 0;
        if (!WinHttpQueryDataAvailable(request, &available)) {
            ok = FALSE;
            break;
        }
        if (available == 0) break;
        DWORD want = available > sizeof(buffer) ? (DWORD)sizeof(buffer) : available;
        DWORD got = 0;
        if (!WinHttpReadData(request, buffer, want, &got) || got == 0) {
            ok = FALSE;
            break;
        }
        DWORD written = 0;
        if (!WriteFile(file, buffer, got, &written, NULL) || written != got) {
            ok = FALSE;
            break;
        }
        received += got;
        if (total > 0) {
            int percent = (int)((received * 100) / total);
            if (percent > 100) percent = 100;
            if (percent != lastPercent) {
                lastPercent = percent;
                post_progress(percent);
                if (percent / 10 != lastLoggedPercent / 10) {
                    lastLoggedPercent = percent;
                    post_log(L"下载进度：%d%%", percent);
                }
            }
        }
    }
    CloseHandle(file);
    WinHttpCloseHandle(request);
    WinHttpCloseHandle(connect);
    WinHttpCloseHandle(session);
    if (!ok || received == 0) {
        DeleteFileW(dest);
        post_log(L"下载中断。");
        return FALSE;
    }
    return TRUE;
}

static BOOL urlmon_download(const wchar_t *url, const wchar_t *dest) {
    HRESULT hr = URLDownloadToFileW(NULL, url, dest, 0, NULL);
    if (SUCCEEDED(hr) && file_exists(dest)) {
        return TRUE;
    }
    DeleteFileW(dest);
    return FALSE;
}

static BOOL curl_download(const wchar_t *url, const wchar_t *dest) {
    wchar_t sys[MAX_PATH];
    if (!GetSystemDirectoryW(sys, MAX_PATH)) return FALSE;
    wchar_t curl[MAX_PATH];
    join_path(curl, MAX_PATH, sys, L"curl.exe");
    if (!file_exists(curl)) return FALSE;
    wchar_t command[16384];
    _snwprintf(command, 16384,
        L"\"%s\" -L --fail --silent --show-error --retry 2 --connect-timeout 20 "
        L"-A \"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        L"(KHTML, like Gecko) Chrome/120.0 Safari/537.36\" -o \"%s\" \"%s\"",
        curl, dest, url);
    command[16383] = L'\0';
    wchar_t output[4096];
    int code = run_process_capture(command, g_temp_dir, output, 4096);
    if (code != 0) {
        if (output[0]) post_log(L"curl: %s", output);
        DeleteFileW(dest);
        return FALSE;
    }
    return file_exists(dest);
}

static void pick_apk(HWND hwnd) {
    OPENFILENAMEW ofn;
    wchar_t file[MAX_PATH];
    file[0] = 0;
    ZeroMemory(&ofn, sizeof(ofn));
    ofn.lStructSize = sizeof(ofn);
    ofn.hwndOwner = hwnd;
    ofn.lpstrFilter = L"Android APK (*.apk)\0*.apk\0All files (*.*)\0*.*\0";
    ofn.lpstrFile = file;
    ofn.nMaxFile = MAX_PATH;
    ofn.lpstrTitle = L"选择 TVGuard APK";
    ofn.Flags = OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR;
    if (!GetOpenFileNameW(&ofn)) return;
    wcscpy(g_selected_apk, file);
    const wchar_t *name = wcsrchr(file, L'\\');
    name = name ? name + 1 : file;
    wchar_t label[MAX_PATH + 32];
    _snwprintf(label, MAX_PATH + 32, L"本地：%s", name);
    label[MAX_PATH + 31] = L'\0';
    SetWindowTextW(g_apk_label, label);
}

static BOOL resolve_latest_apk(wchar_t *out, size_t cap) {
    if (!g_ps_check[0] && !prepare_scripts()) {
        post_log(L"无法准备在线更新脚本，安装助手需要联网下载 APK。");
        return FALSE;
    }
    post_log(L"检查 Gitee 最新版本…");
    wchar_t output[8192];
    int code = run_powershell(g_ps_check, L"", output, 8192);
    if (code != 0 || !output[0]) {
        post_log(L"检查最新版失败；安装助手需要联网下载 APK。");
        return FALSE;
    }
    wchar_t *line_end = wcspbrk(output, L"\r\n");
    if (line_end) *line_end = L'\0';
    wchar_t *bar1 = wcschr(output, L'|');
    if (!bar1) { post_log(L"最新版返回格式异常。"); return FALSE; }
    *bar1 = L'\0';
    wchar_t *bar2 = wcschr(bar1 + 1, L'|');
    if (!bar2) { post_log(L"最新版缺少校验文件。"); return FALSE; }
    *bar2 = L'\0';
    wchar_t *tag = output;
    wchar_t *apk_url = bar1 + 1;
    wchar_t *sha_url = bar2 + 1;
    post_log(L"最新版本：%s", tag);
    if (!g_ps_download[0] && !prepare_scripts()) {
        post_log(L"无法准备下载脚本，安装助手需要联网下载 APK。");
        return FALSE;
    }
    wchar_t dest[MAX_PATH];
    join_path(dest, MAX_PATH, g_temp_dir, L"TVGuard-latest.apk");
    DeleteFileW(dest);
    wchar_t args[8192];
    post_log(L"正在下载 %s…", tag);
    BOOL downloaded = download_http(apk_url, dest);
    if (!downloaded) {
        DeleteFileW(dest);
        if (!g_ps_fallback[0] && !prepare_scripts()) {
            post_log(L"无法准备兼容下载脚本。");
            return FALSE;
        }
        post_log(L"直接下载失败，改用系统代理下载…");
        if (urlmon_download(apk_url, dest)) {
            if (!g_ps_download[0] && !prepare_scripts()) {
                post_log(L"无法准备校验脚本。");
                return FALSE;
            }
            _snwprintf(args, 8192, L"-ShaUrl \"%s\" -OutFile \"%s\"", sha_url, dest);
            args[8191] = L'\0';
            code = run_powershell(g_ps_download, args, output, 8192);
            if (code == 0 && file_exists(dest)) {
                wcscpy(out, dest);
                post_log(L"最新 APK 已下载并校验。");
                return TRUE;
            }
            DeleteFileW(dest);
            post_log(L"系统代理下载的 APK 校验失败。");
        }
        post_log(L"改用浏览器兼容下载…");
        _snwprintf(args, 8192, L"-ApkUrl \"%s\" -ShaUrl \"%s\" -OutFile \"%s\"",
            apk_url, sha_url, dest);
        args[8191] = L'\0';
        code = run_powershell(g_ps_fallback, args, output, 8192);
        if (code != 0 || !file_exists(dest)) {
            DeleteFileW(dest);
            post_log(L"PowerShell 下载失败，尝试系统 curl…");
            if (!curl_download(apk_url, dest)) {
                post_log(L"下载失败；安装助手需要联网下载 APK。");
                return FALSE;
            }
            if (!g_ps_download[0] && !prepare_scripts()) {
                post_log(L"无法准备校验脚本。");
                return FALSE;
            }
            _snwprintf(args, 8192, L"-ShaUrl \"%s\" -OutFile \"%s\"", sha_url, dest);
            args[8191] = L'\0';
            code = run_powershell(g_ps_download, args, output, 8192);
            if (code != 0 || !file_exists(dest)) {
                post_log(L"APK 校验失败；安装助手需要联网下载 APK。");
                return FALSE;
            }
        }
        downloaded = TRUE;
    } else {
        _snwprintf(args, 8192, L"-ShaUrl \"%s\" -OutFile \"%s\"", sha_url, dest);
        args[8191] = L'\0';
        post_log(L"下载完成，正在校验 SHA-256…");
        code = run_powershell(g_ps_download, args, output, 8192);
        if (code != 0 || !file_exists(dest)) {
            post_log(L"APK 校验失败；安装助手需要联网下载 APK。");
            return FALSE;
        }
    }
    wcscpy(out, dest);
    post_log(L"最新 APK 已下载并校验。");
    return TRUE;
}

static BOOL is_checked(HWND h) {
    return h && SendMessageW(h, BM_GETCHECK, 0, 0) == BST_CHECKED;
}

static DWORD WINAPI install_thread(LPVOID param) {
    InstallTask *task = (InstallTask *)param;
    if (!task) return 0;
    wchar_t target[320];
    wcscpy(target, task->target);

    wchar_t out[32768];
    wchar_t args[4096];
    wchar_t apk[MAX_PATH];
    apk[0] = L'\0';
    post_status(1);
    post_log(L"目标电视：%s", target);
    post_log(L"正在启动内置 ADB…");
    run_adb(L"start-server", out, 32768);
    if (out[0]) post_log(L"%s", out);

    _snwprintf(args, 4096, L"connect \"%s\"", target);
    post_log(L"正在连接 %s…", target);
    int code = run_adb(args, out, 32768);
    if (out[0]) post_log(L"%s", out);
    if (code != 0 || wcsstr(out, L"failed") || wcsstr(out, L"cannot")) {
        post_log(L"连接失败：请确认电视已打开 ADB 调试，并和电脑在同一局域网。");
        post_status(4);
        free(task);
        return 0;
    }

    post_log(L"等待电视允许调试…");
    post_status(2);
    BOOL ready = FALSE;
    BOOL unauthorized = FALSE;
    for (int i = 0; i < 30; ++i) {
        run_adb(L"devices", out, 32768);
        ready = device_ready(out, target, &unauthorized);
        if (ready) break;
        if (unauthorized && i == 0) {
            post_log(L"电视尚未授权调试。请看电视屏幕，用遥控器点击“允许/确定”。");
        }
        Sleep(1500);
    }
    if (!ready) {
        post_log(L"等待电视授权超时。");
        post_status(4);
        free(task);
        return 0;
    }

    if (task->local_apk[0]) {
        if (file_exists(task->local_apk)) {
            wcscpy(apk, task->local_apk);
            post_log(L"使用本地 APK：%s", apk);
        } else {
            post_log(L"本地 APK 不存在。");
            post_status(4);
            free(task);
            return 0;
        }
    } else {
        if (!resolve_latest_apk(apk, MAX_PATH)) {
            post_log(L"没有可用的 APK；请联网或手动选择本地 APK。");
            post_status(4);
            free(task);
            return 0;
        }
    }
    if (!file_exists(apk)) {
        post_log(L"没有可用的 APK。");
        post_status(4);
        free(task);
        return 0;
    }
    post_log(L"安装包：%s", apk);

    post_log(L"电视已连接，开始安装 TVGuard…");
    post_status(3);
    _snwprintf(args, 4096, L"-s \"%s\" install -r -g \"%s\"", target, apk);
    code = run_adb(args, out, 32768);
    if (out[0]) post_log(L"%s", out);
    if (code != 0 || wcsstr(out, L"Failure") || wcsstr(out, L"failed")) {
        post_log(L"APK 安装失败。");
        post_status(4);
        free(task);
        return 0;
    }

    post_log(L"安装成功，正在授予所选权限…");
    if (task->notify) {
        _snwprintf(args, 4096, L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.POST_NOTIFICATIONS", target);
        run_adb(args, out, 32768);
    }
    if (task->camera) {
        _snwprintf(args, 4096, L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.CAMERA", target);
        run_adb(args, out, 32768);
    }
    if (task->secure) {
        _snwprintf(args, 4096, L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.WRITE_SECURE_SETTINGS", target);
        run_adb(args, out, 32768);
    }
    if (task->overlay) {
        _snwprintf(args, 4096, L"-s \"%s\" shell appops set com.muyang.tvguard SYSTEM_ALERT_WINDOW allow", target);
        run_adb(args, out, 32768);
        _snwprintf(args, 4096, L"-s \"%s\" shell appops set com.muyang.tvguard ACCESS_RESTRICTED_SETTINGS allow", target);
        run_adb(args, out, 32768);
    }
    if (task->battery) {
        const wchar_t *cmds[] = {
            L"shell dumpsys deviceidle whitelist +com.muyang.tvguard",
            L"shell am set-standby-bucket com.muyang.tvguard active",
            L"shell cmd appops set com.muyang.tvguard START_FOREGROUND allow",
            L"shell cmd appops set com.muyang.tvguard RUN_IN_BACKGROUND allow",
            L"shell appops set com.muyang.tvguard APP_AUTO_START allow",
            L"shell appops set com.muyang.tvguard APP_ASSOC_START allow",
            L"shell appops set com.muyang.tvguard AUTO_START allow",
            L"shell appops set com.muyang.tvguard ASSOC_START allow"
        };
        for (size_t i = 0; i < sizeof(cmds) / sizeof(cmds[0]); ++i) {
            _snwprintf(args, 4096, L"-s \"%s\" %s", target, cmds[i]);
            run_adb(args, out, 32768);
        }
    }
    if (task->listener) {
        const wchar_t *service = L"com.muyang.tvguard/com.muyang.tvguard.revival.RevivalListener";
        _snwprintf(args, 4096, L"-s \"%s\" shell cmd notification allow_listener %s", target, service);
        run_adb(args, out, 32768);
        _snwprintf(args, 4096, L"-s \"%s\" shell settings get secure enabled_notification_listeners", target);
        run_adb(args, out, 32768);
        wchar_t *nl = wcspbrk(out, L"\r\n");
        if (nl) *nl = L'\0';
        if (!wcsstr(out, service)) {
            if (wcscmp(out, L"null") == 0) out[0] = L'\0';
            wchar_t value[4096];
            _snwprintf(value, 4096, L"%s%s%s", out, out[0] ? L":" : L"", service);
            value[4095] = L'\0';
            _snwprintf(args, 4096, L"-s \"%s\" shell settings put secure enabled_notification_listeners \"%s\"", target, value);
            run_adb(args, out, 32768);
        }
        post_log(L"通知监听：已请求授权。");
    }
    if (task->access) {
        const wchar_t *service = L"com.muyang.tvguard/com.muyang.tvguard.LockAccessibilityService";
        _snwprintf(args, 4096, L"-s \"%s\" shell settings get secure enabled_accessibility_services", target);
        run_adb(args, out, 32768);
        wchar_t *nl = wcspbrk(out, L"\r\n");
        if (nl) *nl = L'\0';
        if (!wcsstr(out, service)) {
            if (wcscmp(out, L"null") == 0) out[0] = L'\0';
            wchar_t value[4096];
            _snwprintf(value, 4096, L"%s%s%s", out, out[0] ? L":" : L"", service);
            value[4095] = L'\0';
            _snwprintf(args, 4096, L"-s \"%s\" shell settings put secure enabled_accessibility_services \"%s\"", target, value);
            run_adb(args, out, 32768);
        }
        _snwprintf(args, 4096, L"-s \"%s\" shell settings put secure accessibility_enabled 1", target);
        run_adb(args, out, 32768);
        post_log(L"无障碍：已请求启用。");
    }

    _snwprintf(args, 4096, L"-s \"%s\" shell am start -n com.muyang.tvguard/.MainActivity", target);
    run_adb(args, out, 32768);

    post_log(L"");
    post_log(L"安装与授权完成。");
    post_log(L"请在电视上打开「护苗屏锁 / 护苗屏锁」，设置密码并检查所需权限。");
    post_status(5);
    free(task);
    return 0;
}

static void layout(HWND hwnd) {
    (void)hwnd;
}

static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    switch (msg) {
    case WM_CREATE: {
        g_hwnd = hwnd;
        g_bg_brush = CreateSolidBrush(C_BG);
        g_card_brush = CreateSolidBrush(C_CARD);
        g_edit_brush = CreateSolidBrush(RGB(7, 21, 34));
        g_font = CreateFontW(-17, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Microsoft YaHei UI");
        g_title_font = CreateFontW(-30, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Microsoft YaHei UI");
        g_section_font = CreateFontW(-17, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Microsoft YaHei UI");
        g_small_font = CreateFontW(-14, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Microsoft YaHei UI");
        g_log_font = CreateFontW(-14, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
            DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY, FIXED_PITCH, L"Consolas");

        HICON app_icon = (HICON)LoadImageW(g_instance, MAKEINTRESOURCEW(IDI_APP),
            IMAGE_ICON, 48, 48, LR_DEFAULTCOLOR);
        g_logo = CreateWindowExW(0, L"STATIC", L"",
            WS_CHILD | WS_VISIBLE | SS_ICON,
            30, 16, 48, 48, hwnd, NULL, g_instance, NULL);
        if (app_icon) SendMessageW(g_logo, STM_SETIMAGE, IMAGE_ICON, (LPARAM)app_icon);

        g_title = make_static(hwnd, L"护苗屏锁安装助手", 92, 10, 540, 40, SS_LEFT);
        g_subtitle = make_static(hwnd, L"安装助手 v1.6 · 在线更新 / 本地 APK / 可选权限", 94, 50, 540, 22, SS_LEFT);
        g_version = make_static(hwnd, L"护苗屏锁 2.1.12", 650, 22, 180, 22, SS_RIGHT);

        g_section1 = make_static(hwnd, L"1  准备电视", 50, 90, 720, 24, SS_LEFT);
        g_help = make_static(hwnd,
            L"· 电视和电脑连接同一个 Wi-Fi / 局域网。\r\n"
            L"· 设置 → 关于 → 产品型号，连续点击 7 次进入开发者模式。\r\n"
            L"· 开发者选项 → ADB 调试 / 网络调试，打开。\r\n"
            L"· 电视弹出「允许 USB 调试」时，用遥控器选择允许。",
            50, 114, 780, 70, SS_LEFT);

        g_section2 = make_static(hwnd, L"2  连接并安装", 50, 208, 720, 24, SS_LEFT);
        g_ip_label = make_static(hwnd, L"电视 IP", 50, 236, 100, 22, SS_LEFT);
        g_ip = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", L"",
            WS_CHILD | WS_VISIBLE | ES_AUTOHSCROLL,
            50, 258, 280, 30, hwnd, (HMENU)ID_IP, g_instance, NULL);
        g_port_label = make_static(hwnd, L"端口", 350, 236, 60, 22, SS_LEFT);
        g_port = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", L"5555",
            WS_CHILD | WS_VISIBLE | ES_AUTOHSCROLL | ES_NUMBER,
            350, 258, 90, 30, hwnd, (HMENU)ID_PORT, g_instance, NULL);
        g_install = CreateWindowExW(0, L"BUTTON", L"连接并安装",
            WS_CHILD | WS_VISIBLE | BS_OWNERDRAW,
            460, 252, 230, 42, hwnd, (HMENU)ID_INSTALL, g_instance, NULL);
        g_status = make_static(hwnd, L"等待开始", 50, 302, 760, 22, SS_LEFT);

        g_section3 = make_static(hwnd, L"3  安装源与额外权限", 50, 350, 720, 24, SS_LEFT);
        g_pick_apk = CreateWindowExW(0, L"BUTTON", L"选择本地 APK",
            WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON,
            50, 378, 150, 28, hwnd, (HMENU)ID_PICK_APK, g_instance, NULL);
        g_apk_label = make_static(hwnd,
            L"默认：安装时自动下载 Gitee 最新版",
            215, 382, 610, 22, SS_LEFT);
        g_latest_label = make_static(hwnd,
            L"Gitee 最新版：安装时自动请求；也可选择本地 APK",
            50, 408, 780, 22, SS_LEFT);

        g_opt_notify = CreateWindowExW(0, L"BUTTON", L"通知权限",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            50, 434, 140, 22, hwnd, (HMENU)ID_OPT_NOTIFY, g_instance, NULL);
        g_opt_camera = CreateWindowExW(0, L"BUTTON", L"相机（人脸）",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            200, 434, 150, 22, hwnd, (HMENU)ID_OPT_CAMERA, g_instance, NULL);
        g_opt_battery = CreateWindowExW(0, L"BUTTON", L"电池 / 后台保活",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            360, 434, 160, 22, hwnd, (HMENU)ID_OPT_BATTERY, g_instance, NULL);
        g_opt_overlay = CreateWindowExW(0, L"BUTTON", L"悬浮窗 / 受限设置",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            530, 434, 180, 22, hwnd, (HMENU)ID_OPT_OVERLAY, g_instance, NULL);
        g_opt_secure = CreateWindowExW(0, L"BUTTON", L"WRITE_SECURE_SETTINGS",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            50, 462, 220, 22, hwnd, (HMENU)ID_OPT_SECURE, g_instance, NULL);
        g_opt_listener = CreateWindowExW(0, L"BUTTON", L"通知监听（快速复活）",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            290, 462, 210, 22, hwnd, (HMENU)ID_OPT_LISTENER, g_instance, NULL);
        g_opt_access = CreateWindowExW(0, L"BUTTON", L"无障碍（防逃逸看护）",
            WS_CHILD | WS_VISIBLE | BS_AUTOCHECKBOX,
            520, 462, 200, 22, hwnd, (HMENU)ID_OPT_ACCESS, g_instance, NULL);
        SendMessageW(g_opt_notify, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_camera, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_battery, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_overlay, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_secure, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_listener, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(g_opt_access, BM_SETCHECK, BST_CHECKED, 0);

        g_section4 = make_static(hwnd, L"4  安装日志", 50, 526, 720, 24, SS_LEFT);
        g_log = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT",
            L"准备就绪。可自动检查 Gitee 最新版，或选择本地 APK。",
            WS_CHILD | WS_VISIBLE | ES_MULTILINE | ES_READONLY | WS_VSCROLL | ES_AUTOVSCROLL,
            50, 550, 780, 94, hwnd, (HMENU)ID_LOG, g_instance, NULL);
        g_footer = make_static(hwnd,
            L"内置 ADB · TVGuard 2.1.12 · 安装助手 v1.6 · 安装后请设置密码并检查权限",
            30, 660, 820, 20, SS_LEFT);

        SendMessageW(g_title, WM_SETFONT, (WPARAM)g_title_font, TRUE);
        SendMessageW(g_subtitle, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_version, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_section1, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_section2, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_section3, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_section4, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_help, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_pick_apk, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_apk_label, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_latest_label, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_notify, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_camera, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_battery, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_overlay, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_secure, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_listener, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_opt_access, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_footer, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_ip_label, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_port_label, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_ip, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(g_port, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(g_install, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(g_status, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_log, WM_SETFONT, (WPARAM)g_log_font, TRUE);
        SendMessageW(g_log, EM_SETMARGINS, EC_LEFTMARGIN | EC_RIGHTMARGIN, MAKELPARAM(8, 8));
        return 0;
    }
    case WM_APP_LOG: {
        wchar_t *text = (wchar_t *)lParam;
        if (text) {
            int len = GetWindowTextLengthW(g_log);
            SendMessageW(g_log, EM_SETSEL, len, len);
            SendMessageW(g_log, EM_REPLACESEL, FALSE, (LPARAM)text);
            SendMessageW(g_log, EM_REPLACESEL, FALSE, (LPARAM)L"\r\n");
            SendMessageW(g_log, EM_SCROLLCARET, 0, 0);
            free(text);
        }
        return 0;
    }
    case WM_APP_STATUS: {
        const wchar_t *text = L"";
        switch (wParam) {
        case 1: text = L"正在启动 ADB 并连接电视…"; break;
        case 2: text = L"等待电视允许调试…"; break;
        case 3: text = L"电视已连接，正在安装…"; break;
        case 4: text = L"安装失败"; break;
        case 5: text = L"安装完成"; break;
        }
        if (wParam == 1 || wParam == 2 || wParam == 3) g_status_color = C_GOLD;
        else if (wParam == 4) g_status_color = C_RED;
        else if (wParam == 5) g_status_color = C_GREEN;
        SetWindowTextW(g_status, text);
        InvalidateRect(g_status, NULL, TRUE);
        if (wParam == 4 || wParam == 5) {
            EnableWindow(g_install, TRUE);
            SetWindowTextW(g_install, L"连接并安装");
        }
        return 0;
    }
    case WM_COMMAND:
        if (LOWORD(wParam) == ID_PICK_APK) {
            pick_apk(hwnd);
            return 0;
        }
        if (LOWORD(wParam) == ID_INSTALL) {
            wchar_t target[320];
            if (!build_target(target, 320)) {
                MessageBoxW(hwnd, L"请输入正确的电视 IP 和端口。", APP_TITLE, MB_ICONWARNING);
                return 0;
            }
            InstallTask *task = (InstallTask *)calloc(1, sizeof(InstallTask));
            if (!task) {
                MessageBoxW(hwnd, L"内存不足。", APP_TITLE, MB_ICONERROR);
                return 0;
            }
            wcscpy(task->target, target);
            wcscpy(task->local_apk, g_selected_apk);
            task->notify = is_checked(g_opt_notify);
            task->camera = is_checked(g_opt_camera);
            task->battery = is_checked(g_opt_battery);
            task->overlay = is_checked(g_opt_overlay);
            task->secure = is_checked(g_opt_secure);
            task->listener = is_checked(g_opt_listener);
            task->access = is_checked(g_opt_access);
            EnableWindow(g_install, FALSE);
            SetWindowTextW(g_install, L"安装中…");
            HANDLE thread = CreateThread(NULL, 0, install_thread, task, 0, NULL);
            if (thread) CloseHandle(thread);
            else {
                free(task);
                EnableWindow(g_install, TRUE);
                SetWindowTextW(g_install, L"连接并安装");
            }
        }
        return 0;
    case WM_CTLCOLORSTATIC: {
        HDC hdc = (HDC)wParam;
        HWND ctl = (HWND)lParam;
        if (ctl == g_log) {
            SetTextColor(hdc, C_TEXT);
            SetBkColor(hdc, RGB(7, 21, 34));
            return (LRESULT)g_edit_brush;
        }
        SetBkMode(hdc, OPAQUE);
        if (ctl == g_section1 || ctl == g_section2 || ctl == g_section3 || ctl == g_section4) {
            SetTextColor(hdc, C_GOLD);
        } else if (ctl == g_status) {
            SetTextColor(hdc, g_status_color);
        } else if (ctl == g_title) {
            SetTextColor(hdc, C_TEXT);
        } else if (ctl == g_subtitle || ctl == g_version || ctl == g_footer) {
            SetTextColor(hdc, C_MUTED);
        } else {
            SetTextColor(hdc, C_MUTED);
        }
        if (ctl == g_title || ctl == g_subtitle || ctl == g_version || ctl == g_footer || ctl == g_logo) {
            SetBkColor(hdc, C_BG);
            return (LRESULT)g_bg_brush;
        }
        SetBkColor(hdc, C_CARD);
        return (LRESULT)g_card_brush;
    }
    case WM_PAINT: {
        PAINTSTRUCT ps;
        HDC dc = BeginPaint(hwnd, &ps);
        RECT client;
        GetClientRect(hwnd, &client);
        FillRect(dc, &client, g_bg_brush);
        RECT card1 = {28, 82, 852, 192};
        RECT card2 = {28, 200, 852, 334};
        RECT card3 = {28, 342, 852, 510};
        RECT card4 = {28, 518, 852, 650};
        draw_card(dc, &card1);
        draw_card(dc, &card2);
        draw_card(dc, &card3);
        draw_card(dc, &card4);
        HPEN line = CreatePen(PS_SOLID, 1, C_BORDER);
        HGDIOBJ old = SelectObject(dc, line);
        MoveToEx(dc, 28, 78, NULL);
        LineTo(dc, 852, 78);
        SelectObject(dc, old);
        DeleteObject(line);
        EndPaint(hwnd, &ps);
        return 0;
    }
    case WM_DRAWITEM: {
        DRAWITEMSTRUCT *dis = (DRAWITEMSTRUCT *)lParam;
        if (dis && dis->CtlID == ID_INSTALL) {
            BOOL disabled = (dis->itemState & ODS_DISABLED) != 0;
            BOOL selected = (dis->itemState & ODS_SELECTED) != 0;
            COLORREF fill = disabled ? RGB(45, 64, 78) : (selected ? RGB(210, 160, 85) : C_GOLD);
            HBRUSH brush = CreateSolidBrush(fill);
            HPEN pen = CreatePen(PS_SOLID, 1, fill);
            HGDIOBJ old_brush = SelectObject(dis->hDC, brush);
            HGDIOBJ old_pen = SelectObject(dis->hDC, pen);
            RoundRect(dis->hDC, dis->rcItem.left, dis->rcItem.top,
                dis->rcItem.right, dis->rcItem.bottom, 14, 14);
            SelectObject(dis->hDC, old_brush);
            SelectObject(dis->hDC, old_pen);
            DeleteObject(brush);
            DeleteObject(pen);
            SetBkMode(dis->hDC, TRANSPARENT);
            SetTextColor(dis->hDC, disabled ? C_MUTED : RGB(23, 35, 49));
            wchar_t text[128];
            GetWindowTextW(dis->hwndItem, text, 128);
            HFONT old_font = SelectObject(dis->hDC, g_font);
            DrawTextW(dis->hDC, text, -1, &dis->rcItem,
                DT_CENTER | DT_VCENTER | DT_SINGLELINE);
            SelectObject(dis->hDC, old_font);
            if (dis->itemState & ODS_FOCUS) {
                RECT focus = dis->rcItem;
                InflateRect(&focus, -4, -4);
                DrawFocusRect(dis->hDC, &focus);
            }
            return TRUE;
        }
        break;
    }
    case WM_ERASEBKGND: {
        RECT r;
        GetClientRect(hwnd, &r);
        FillRect((HDC)wParam, &r, g_bg_brush);
        return 1;
    }
    case WM_SIZE:
        InvalidateRect(hwnd, NULL, TRUE);
        return 0;
    case WM_APP_PROGRESS: {
        wchar_t text[64];
        _snwprintf(text, 64, L"下载最新 APK %d%%", (int)wParam);
        text[63] = L'\0';
        g_status_color = C_GOLD;
        SetWindowTextW(g_status, text);
        InvalidateRect(g_status, NULL, TRUE);
        return 0;
    }
    case WM_DESTROY:
        if (g_font) DeleteObject(g_font);
        if (g_title_font) DeleteObject(g_title_font);
        if (g_section_font) DeleteObject(g_section_font);
        if (g_small_font) DeleteObject(g_small_font);
        if (g_log_font) DeleteObject(g_log_font);
        if (g_bg_brush) DeleteObject(g_bg_brush);
        if (g_card_brush) DeleteObject(g_card_brush);
        if (g_edit_brush) DeleteObject(g_edit_brush);
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

int WINAPI WinMain(HINSTANCE instance, HINSTANCE previous, LPSTR command_line, int show) {
    SetProcessDPIAware();
    (void)previous;
    (void)command_line;
    g_instance = instance;
    SetEnvironmentVariableW(L"ADB_MDNS", L"0");

    wchar_t self[MAX_PATH];
    if (!GetModuleFileNameW(NULL, self, MAX_PATH)) return 1;
    wchar_t *slash = wcsrchr(self, L'\\');
    if (!slash) return 1;
    *slash = L'\0';
    join_path(g_runtime_dir, MAX_PATH, self, L"runtime");
    wchar_t adb_dir[MAX_PATH];
    join_path(adb_dir, MAX_PATH, g_runtime_dir, L"adb");
    join_path(g_adb_path, MAX_PATH, adb_dir, L"adb.exe");
    prepare_scripts();

    INITCOMMONCONTROLSEX icc;
    icc.dwSize = sizeof(icc);
    icc.dwICC = ICC_STANDARD_CLASSES;
    InitCommonControlsEx(&icc);

    WNDCLASSEXW wc;
    ZeroMemory(&wc, sizeof(wc));
    wc.cbSize = sizeof(wc);
    wc.style = CS_HREDRAW | CS_VREDRAW;
    wc.lpfnWndProc = WndProc;
    wc.hInstance = instance;
    wc.hCursor = LoadCursor(NULL, IDC_ARROW);
    wc.hIcon = LoadIconW(instance, MAKEINTRESOURCEW(IDI_APP));
    if (!wc.hIcon) wc.hIcon = LoadIconW(NULL, IDI_APPLICATION);
    wc.hIconSm = (HICON)LoadImageW(instance, MAKEINTRESOURCEW(IDI_APP),
        IMAGE_ICON, 32, 32, LR_DEFAULTCOLOR);
    if (!wc.hIconSm) wc.hIconSm = wc.hIcon;
    wc.hbrBackground = NULL;
    wc.lpszClassName = L"TVGuardNativeInstaller";
    if (!RegisterClassExW(&wc)) return 1;

    RECT rect = {0, 0, 880, 680};
    DWORD style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
    AdjustWindowRect(&rect, style, FALSE);
    int win_w = rect.right - rect.left;
    int win_h = rect.bottom - rect.top;
    RECT work;
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
    int work_w = work.right - work.left;
    int work_h = work.bottom - work.top;
    if (win_w > work_w) win_w = work_w;
    if (win_h > work_h) win_h = work_h;
    int win_x = work.left + (work_w - win_w) / 2;
    int win_y = work.top + (work_h - win_h) / 2;
    HWND hwnd = CreateWindowExW(0, wc.lpszClassName, APP_TITLE,
        style, win_x, win_y, win_w, win_h,
        NULL, NULL, instance, NULL);
    if (!hwnd) return 1;
    ShowWindow(hwnd, show);
    UpdateWindow(hwnd);

    MSG msg;
    while (GetMessageW(&msg, NULL, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    return (int)msg.wParam;
}
