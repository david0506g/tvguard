#define UNICODE
#define _UNICODE
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <commctrl.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <wchar.h>

#define APP_TITLE L"TVGuard 安装助手"
#define ID_IP 1001
#define ID_PORT 1002
#define ID_INSTALL 1003
#define ID_LOG 1004
#define ID_STATUS 1005
#define WM_APP_LOG (WM_APP + 11)
#define WM_APP_STATUS (WM_APP + 12)
#define WM_APP_DONE (WM_APP + 13)

static HINSTANCE g_instance;
static HWND g_hwnd, g_ip, g_port, g_install, g_log, g_status;
static HWND g_title, g_subtitle, g_version, g_section1, g_section2, g_section3;
static HWND g_help, g_footer, g_ip_label, g_port_label, g_log_label;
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
static wchar_t g_apk_path[MAX_PATH];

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

static DWORD WINAPI install_thread(LPVOID param) {
    wchar_t target[320];
    wcscpy(target, (const wchar_t *)param);
    free(param);

    wchar_t out[32768];
    post_status(1);
    post_log(L"目标电视：%s", target);
    post_log(L"正在启动内置 ADB…");
    run_adb(L"start-server", out, 32768);
    if (out[0]) post_log(L"%s", out);

    wchar_t args[1024];
    _snwprintf(args, 1024, L"connect \"%s\"", target);
    post_log(L"正在连接 %s…", target);
    int code = run_adb(args, out, 32768);
    if (out[0]) post_log(L"%s", out);
    if (code != 0 || wcsstr(out, L"failed") || wcsstr(out, L"cannot")) {
        post_log(L"连接失败：请确认电视已打开 ADB 调试，并和电脑在同一局域网。");
        post_status(4);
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
        return 0;
    }

    post_log(L"电视已连接，开始安装 TVGuard…");
    post_status(3);
    _snwprintf(args, 1024, L"-s \"%s\" install -r -g \"%s\"", target, g_apk_path);
    code = run_adb(args, out, 32768);
    if (out[0]) post_log(L"%s", out);
    if (code != 0 || wcsstr(out, L"Failure") || wcsstr(out, L"failed")) {
        post_log(L"APK 安装失败。");
        post_status(4);
        return 0;
    }

    post_log(L"安装成功，正在授予基础权限…");
    const wchar_t *grants[] = {
        L"-s \"%s\" shell appops set com.muyang.tvguard SYSTEM_ALERT_WINDOW allow",
        L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.POST_NOTIFICATIONS",
        L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.CAMERA",
        L"-s \"%s\" shell pm grant com.muyang.tvguard android.permission.WRITE_SECURE_SETTINGS",
        L"-s \"%s\" shell appops set com.muyang.tvguard ACCESS_RESTRICTED_SETTINGS allow",
        L"-s \"%s\" shell dumpsys deviceidle whitelist +com.muyang.tvguard",
        L"-s \"%s\" shell am set-standby-bucket com.muyang.tvguard active",
        L"-s \"%s\" shell cmd appops set com.muyang.tvguard START_FOREGROUND allow",
        L"-s \"%s\" shell cmd appops set com.muyang.tvguard RUN_IN_BACKGROUND allow",
        L"-s \"%s\" shell cmd notification allow_listener com.muyang.tvguard/com.muyang.tvguard.revival.RevivalListener",
        L"-s \"%s\" shell am start -n com.muyang.tvguard/.MainActivity"
    };
    for (size_t i = 0; i < sizeof(grants) / sizeof(grants[0]); ++i) {
        _snwprintf(args, 1024, grants[i], target);
        args[1023] = L'\0';
        run_adb(args, out, 32768);
    }

    post_log(L"");
    post_log(L"安装与基础授权完成。");
    post_log(L"请在电视上打开「护苗屏锁 / 电视守护」，设置密码并启用无障碍。");
    post_status(5);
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

        g_title = make_static(hwnd, L"TVGuard 安装助手", 98, 22, 540, 42, SS_LEFT);
        g_subtitle = make_static(hwnd, L"电视守护 · 一条龙 ADB 安装与授权", 100, 66, 540, 22, SS_LEFT);
        g_version = make_static(hwnd, L"TVGuard 2.1.3", 680, 32, 170, 22, SS_RIGHT);

        g_section1 = make_static(hwnd, L"1  准备电视", 50, 130, 720, 24, SS_LEFT);
        g_help = make_static(hwnd,
            L"· 电视和电脑连接同一个 Wi-Fi / 局域网。\r\n"
            L"· 设置 → 关于 → 产品型号，连续点击 7 次进入开发者模式。\r\n"
            L"· 开发者选项 → ADB 调试 / 网络调试，打开。\r\n"
            L"· 电视弹出「允许 USB 调试」时，用遥控器选择允许。",
            50, 160, 780, 104, SS_LEFT);

        g_section2 = make_static(hwnd, L"2  连接并安装", 50, 305, 720, 24, SS_LEFT);
        g_ip_label = make_static(hwnd, L"电视 IP", 50, 343, 100, 22, SS_LEFT);
        g_ip = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", L"",
            WS_CHILD | WS_VISIBLE | ES_AUTOHSCROLL,
            50, 368, 280, 34, hwnd, (HMENU)ID_IP, g_instance, NULL);
        g_port_label = make_static(hwnd, L"端口", 350, 343, 60, 22, SS_LEFT);
        g_port = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", L"5555",
            WS_CHILD | WS_VISIBLE | ES_AUTOHSCROLL | ES_NUMBER,
            350, 368, 90, 34, hwnd, (HMENU)ID_PORT, g_instance, NULL);
        g_install = CreateWindowExW(0, L"BUTTON", L"连接并安装",
            WS_CHILD | WS_VISIBLE | BS_OWNERDRAW,
            460, 360, 230, 46, hwnd, (HMENU)ID_INSTALL, g_instance, NULL);
        g_status = make_static(hwnd, L"等待开始", 50, 416, 760, 24, SS_LEFT);

        g_section3 = make_static(hwnd, L"安装日志", 50, 477, 720, 24, SS_LEFT);
        g_log = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT",
            L"准备就绪。内置 ADB 和 TVGuard APK，无需额外安装。",
            WS_CHILD | WS_VISIBLE | ES_MULTILINE | ES_READONLY | WS_VSCROLL | ES_AUTOVSCROLL,
            50, 505, 780, 170, hwnd, (HMENU)ID_LOG, g_instance, NULL);
        g_footer = make_static(hwnd,
            L"内置 ADB · TVGuard 2.1.3 · 安装完成后请在电视上设置密码并启用无障碍",
            30, 725, 820, 20, SS_LEFT);

        SendMessageW(g_title, WM_SETFONT, (WPARAM)g_title_font, TRUE);
        SendMessageW(g_subtitle, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_version, WM_SETFONT, (WPARAM)g_small_font, TRUE);
        SendMessageW(g_section1, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_section2, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_section3, WM_SETFONT, (WPARAM)g_section_font, TRUE);
        SendMessageW(g_help, WM_SETFONT, (WPARAM)g_small_font, TRUE);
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
        if (LOWORD(wParam) == ID_INSTALL) {
            wchar_t target[320];
            if (!build_target(target, 320)) {
                MessageBoxW(hwnd, L"请输入正确的电视 IP 和端口。", APP_TITLE, MB_ICONWARNING);
                return 0;
            }
            if (!file_exists(g_apk_path)) {
                MessageBoxW(hwnd, L"runtime\\TVGuard-2.1.3.apk 不存在，请完整解压安装包。", APP_TITLE, MB_ICONERROR);
                return 0;
            }
            EnableWindow(g_install, FALSE);
            SetWindowTextW(g_install, L"安装中…");
            wchar_t *copy = _wcsdup(target);
            HANDLE thread = CreateThread(NULL, 0, install_thread, copy, 0, NULL);
            if (thread) CloseHandle(thread);
            else {
                free(copy);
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
        if (ctl == g_section1 || ctl == g_section2 || ctl == g_section3) {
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
        if (ctl == g_title || ctl == g_subtitle || ctl == g_version || ctl == g_footer) {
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
        RECT card1 = {28, 112, 852, 280};
        RECT card2 = {28, 289, 852, 449};
        RECT card3 = {28, 461, 852, 706};
        draw_card(dc, &card1);
        draw_card(dc, &card2);
        draw_card(dc, &card3);
        HPEN line = CreatePen(PS_SOLID, 1, C_BORDER);
        HGDIOBJ old = SelectObject(dc, line);
        MoveToEx(dc, 28, 100, NULL);
        LineTo(dc, 852, 100);
        SelectObject(dc, old);
        DeleteObject(line);
        draw_logo(dc);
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
    (void)previous;
    (void)command_line;
    g_instance = instance;
    SetProcessDPIAware();

    wchar_t self[MAX_PATH];
    if (!GetModuleFileNameW(NULL, self, MAX_PATH)) return 1;
    wchar_t *slash = wcsrchr(self, L'\\');
    if (!slash) return 1;
    *slash = L'\0';
    join_path(g_runtime_dir, MAX_PATH, self, L"runtime");
    wchar_t adb_dir[MAX_PATH];
    join_path(adb_dir, MAX_PATH, g_runtime_dir, L"adb");
    join_path(g_adb_path, MAX_PATH, adb_dir, L"adb.exe");
    join_path(g_apk_path, MAX_PATH, g_runtime_dir, L"TVGuard-2.1.3.apk");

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
    wc.hIcon = LoadIcon(NULL, IDI_APPLICATION);
    wc.hIconSm = LoadIcon(NULL, IDI_APPLICATION);
    wc.hbrBackground = NULL;
    wc.lpszClassName = L"TVGuardNativeInstaller";
    if (!RegisterClassExW(&wc)) return 1;

    RECT rect = {0, 0, 880, 780};
    DWORD style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
    AdjustWindowRect(&rect, style, FALSE);
    int win_w = rect.right - rect.left;
    int win_h = rect.bottom - rect.top;
    int screen_w = GetSystemMetrics(SM_CXSCREEN);
    int screen_h = GetSystemMetrics(SM_CYSCREEN);
    int win_x = (screen_w - win_w) / 2;
    int win_y = (screen_h - win_h) / 2;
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
