#include "win32_window.h"

#include <dwmapi.h>
#include <flutter_windows.h>
#include <shobjidl.h>
#include <windowsx.h>

#include <algorithm>
#include <cmath>

#include "resource.h"

namespace {

#ifndef DWMWA_USE_IMMERSIVE_DARK_MODE
#define DWMWA_USE_IMMERSIVE_DARK_MODE 20
#endif
#ifndef DWMWA_WINDOW_CORNER_PREFERENCE
#define DWMWA_WINDOW_CORNER_PREFERENCE 33
#endif
#ifndef DWMWA_BORDER_COLOR
#define DWMWA_BORDER_COLOR 34
#endif

constexpr DWORD kDwmwcpDoNotRound = 1;
constexpr DWORD kDwmwcpRound = 2;
constexpr DWORD kDwmwaColorNone = 0xFFFFFFFE;

constexpr const wchar_t kWindowClassName[] = L"SONIVA_FLUTTER_WIN32_WINDOW";
constexpr const wchar_t kChildHostProp[] = L"SONIVA_WIN32_HOST";
static int g_active_window_count = 0;

bool IsResizeHitCode(WPARAM hit) {
  switch (hit) {
    case HTLEFT:
    case HTRIGHT:
    case HTTOP:
    case HTBOTTOM:
    case HTTOPLEFT:
    case HTTOPRIGHT:
    case HTBOTTOMLEFT:
    case HTBOTTOMRIGHT:
      return true;
    default:
      return false;
  }
}

LPWSTR ResizeCursorForHit(WPARAM hit) {
  switch (hit) {
    case HTLEFT:
    case HTRIGHT:
      return IDC_SIZEWE;
    case HTTOP:
    case HTBOTTOM:
      return IDC_SIZENS;
    case HTTOPLEFT:
    case HTBOTTOMRIGHT:
      return IDC_SIZENWSE;
    case HTTOPRIGHT:
    case HTBOTTOMLEFT:
      return IDC_SIZENESW;
    default:
      return nullptr;
  }
}

using EnableNonClientDpiScaling = BOOL __stdcall(HWND hwnd);

void EnableFullDpiSupportIfAvailable(HWND hwnd) {
  HMODULE user32_module = LoadLibraryA("User32.dll");
  if (!user32_module) return;
  auto fn = reinterpret_cast<EnableNonClientDpiScaling*>(
      GetProcAddress(user32_module, "EnableNonClientDpiScaling"));
  if (fn != nullptr) fn(hwnd);
  FreeLibrary(user32_module);
}

void ComputeWmExemptStyles(DWORD style, DWORD ex_style, DWORD* out_style,
                           DWORD* out_ex) {
  const DWORD clear_st =
      WS_CAPTION | WS_THICKFRAME | WS_MAXIMIZEBOX | WS_BORDER | WS_DLGFRAME;
  const DWORD add_st = WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU |
                       WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
  const DWORD clear_ex =
      WS_EX_TOOLWINDOW | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE |
      WS_EX_DLGMODALFRAME;
  *out_style = (style & ~clear_st) | add_st;
  *out_ex = (ex_style & ~clear_ex) | WS_EX_APPWINDOW;
}

std::string WideToUtf8(const std::wstring& w) {
  if (w.empty()) return {};
  int needed = WideCharToMultiByte(CP_UTF8, 0, w.c_str(),
                                   static_cast<int>(w.size()), nullptr, 0,
                                   nullptr, nullptr);
  if (needed <= 0) return {};
  std::string out(static_cast<size_t>(needed), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w.c_str(), static_cast<int>(w.size()),
                      out.data(), needed, nullptr, nullptr);
  return out;
}

}  // namespace

class WindowClassRegistrar {
 public:
  static WindowClassRegistrar* GetInstance() {
    if (!instance_) instance_ = new WindowClassRegistrar();
    return instance_;
  }
  const wchar_t* GetWindowClass();
  void UnregisterWindowClass();

 private:
  WindowClassRegistrar() = default;
  static WindowClassRegistrar* instance_;
  bool class_registered_ = false;
};

WindowClassRegistrar* WindowClassRegistrar::instance_ = nullptr;

const wchar_t* WindowClassRegistrar::GetWindowClass() {
  if (!class_registered_) {
    WNDCLASS window_class{};
    window_class.hCursor = LoadCursor(nullptr, IDC_ARROW);
    window_class.lpszClassName = kWindowClassName;
    window_class.style = 0;
    window_class.hInstance = GetModuleHandle(nullptr);
    window_class.hIcon =
        LoadIcon(window_class.hInstance, MAKEINTRESOURCE(IDI_APP_ICON));
    window_class.lpfnWndProc = Win32Window::WndProc;
    RegisterClass(&window_class);
    class_registered_ = true;
  }
  return kWindowClassName;
}

void WindowClassRegistrar::UnregisterWindowClass() {
  UnregisterClass(kWindowClassName, nullptr);
  class_registered_ = false;
}

Win32Window::Win32Window() { ++g_active_window_count; }

Win32Window::~Win32Window() {
  --g_active_window_count;
  Destroy();
}

HWND Win32Window::EnsureOwnerWindow() {
  if (owner_handle_ != nullptr && IsWindow(owner_handle_)) {
    return owner_handle_;
  }
  owner_handle_ = CreateWindowExW(
      WS_EX_TOOLWINDOW, L"STATIC", L"__SonivaWmOwner", WS_POPUP, 0, 0, 0, 0,
      nullptr, nullptr, GetModuleHandle(nullptr), nullptr);
  return owner_handle_;
}

RECT Win32Window::MonitorWorkArea(HWND const window) {
  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  HMONITOR mon =
      MonitorFromWindow(window ? window : GetDesktopWindow(),
                        MONITOR_DEFAULTTONEAREST);
  if (mon && GetMonitorInfoW(mon, &mi)) {
    return mi.rcWork;
  }
  RECT wa{};
  if (SystemParametersInfoW(SPI_GETWORKAREA, 0, &wa, 0)) {
    return wa;
  }
  return RECT{0, 0, 1920, 1040};
}

double Win32Window::DpiScale(HWND const window) {
  if (window) {
    UINT dpi = FlutterDesktopGetDpiForHWND(window);
    if (dpi >= 72) return static_cast<double>(dpi) / 96.0;
  }
  HMONITOR mon = MonitorFromPoint(POINT{0, 0}, MONITOR_DEFAULTTOPRIMARY);
  UINT dpi = FlutterDesktopGetDpiForMonitor(mon);
  return dpi >= 72 ? static_cast<double>(dpi) / 96.0 : 1.0;
}

void Win32Window::ApplyDwm(HWND const window, bool dark, bool rounded) {
  if (!window) return;
  BOOL d = dark ? TRUE : FALSE;
  DWORD pref = rounded ? kDwmwcpRound : kDwmwcpDoNotRound;
  DWORD border = kDwmwaColorNone;
  DwmSetWindowAttribute(window, DWMWA_USE_IMMERSIVE_DARK_MODE, &d, sizeof(d));
  DwmSetWindowAttribute(window, DWMWA_WINDOW_CORNER_PREFERENCE, &pref,
                        sizeof(pref));
  DwmSetWindowAttribute(window, DWMWA_BORDER_COLOR, &border, sizeof(border));
}

bool Win32Window::Create(const std::wstring& title,
                         const Point& origin,
                         const Size& size) {
  Destroy();

  const wchar_t* window_class =
      WindowClassRegistrar::GetInstance()->GetWindowClass();
  const POINT target_point = {static_cast<LONG>(origin.x),
                              static_cast<LONG>(origin.y)};
  HMONITOR monitor = MonitorFromPoint(target_point, MONITOR_DEFAULTTONEAREST);
  UINT dpi = FlutterDesktopGetDpiForMonitor(monitor);
  double scale = dpi >= 72 ? static_cast<double>(dpi) / 96.0 : 1.0;

  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  RECT wa{0, 0, 1920, 1040};
  if (monitor && GetMonitorInfoW(monitor, &mi)) {
    wa = mi.rcWork;
  }

  int pw = std::clamp(static_cast<int>(std::lround(size.width * scale)), 640,
                      static_cast<int>(wa.right - wa.left));
  int ph = std::clamp(static_cast<int>(std::lround(size.height * scale)), 540,
                      static_cast<int>(wa.bottom - wa.top));
  int cx = wa.left + std::max(0, static_cast<int>(wa.right - wa.left) - pw) / 2;
  int cy = wa.top + std::max(0, static_cast<int>(wa.bottom - wa.top) - ph) / 2;

  HWND owner = wm_managed_ ? nullptr : EnsureOwnerWindow();
  DWORD st = 0;
  DWORD ex = 0;
  if (!wm_managed_) {
    ComputeWmExemptStyles(0, 0, &st, &ex);
  } else {
    st = WS_POPUP | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX |
         WS_SYSMENU | WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
    ex = WS_EX_APPWINDOW;
  }

  HWND window = CreateWindowExW(ex, window_class, title.c_str(), st, cx, cy, pw,
                                ph, owner, nullptr, GetModuleHandle(nullptr),
                                this);
  if (!window) {
    return false;
  }

  ApplyDwm(window, dark_mode_, true);
  SetWindowPos(window, nullptr, 0, 0, 0, 0,
               SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE |
                   SWP_FRAMECHANGED);

  return OnCreate();
}

bool Win32Window::Show() {
  if (!window_handle_) return false;
  shown_once_ = true;
  BOOL res = ShowWindow(window_handle_, SW_SHOW);
  SetForegroundWindow(window_handle_);
  return res != FALSE;
}

void Win32Window::StartWindowDrag() {
  if (!window_handle_) return;
  if ((GetAsyncKeyState(VK_LBUTTON) & 0x8000) == 0) return;
  if (!wm_managed_ && custom_maximized_) {
    // Un-maximize smoothly around cursor X before dragging so `custom_maximized_` never sticks!
    POINT pt{};
    RECT cur{};
    if (GetCursorPos(&pt) && GetWindowRect(window_handle_, &cur) && has_saved_rect_) {
      double scale = DpiScale(window_handle_);
      LONG min_w = static_cast<LONG>(std::lround(460.0 * scale));
      LONG min_h = static_cast<LONG>(std::lround(560.0 * scale));
      LONG rw = std::max(min_w, saved_restore_rect_.right - saved_restore_rect_.left);
      LONG rh = std::max(min_h, saved_restore_rect_.bottom - saved_restore_rect_.top);
      double frac = cur.right > cur.left
          ? static_cast<double>(pt.x - cur.left) / static_cast<double>(cur.right - cur.left)
          : 0.5;
      frac = std::max(0.1, std::min(0.9, frac));
      LONG nl = pt.x - static_cast<LONG>(std::lround(rw * frac));
      LONG nt = std::max(cur.top, pt.y - static_cast<LONG>(std::lround(22.0 * scale)));
      custom_maximized_ = false;
      ApplyDwm(window_handle_, dark_mode_, true);
      SetWindowPos(window_handle_, nullptr, nl, nt, rw, rh,
                   SWP_NOZORDER | SWP_FRAMECHANGED);
    }
  }
  ReleaseCapture();
  // Post asynchronously so the Flutter MethodChannel handler returns BEFORE Windows enters its modal drag loop!
  PostMessageW(window_handle_, WM_NCLBUTTONDOWN, HTCAPTION, 0);
}

void Win32Window::MinimizeWindow() {
  if (!window_handle_) return;
  // Match MverseXR: NEVER detach GWLP_HWNDPARENT on minimize! Keeping the hidden
  // WS_EX_TOOLWINDOW owner + WS_EX_APPWINDOW permanently attached prevents tiling WMs
  // (GlazeWM, Komorebi, Astur, FancyWM) from capturing the window on restore.
  if (!wm_managed_) {
    EnsureWmExemptLocked();
  }
  ShowWindow(window_handle_, SW_MINIMIZE);
}

void Win32Window::EnsureWmExemptLocked() {
  if (!window_handle_ || wm_managed_ || in_wm_lock_) return;
  in_wm_lock_ = true;
  HWND owner = EnsureOwnerWindow();
  bool changed = false;
  if (owner) {
    HWND cur_owner = GetWindow(window_handle_, GW_OWNER);
    if (cur_owner != owner) {
      SetWindowLongPtrW(window_handle_, GWLP_HWNDPARENT,
                        reinterpret_cast<LONG_PTR>(owner));
      changed = true;
    }
  }
  DWORD cur_st =
      static_cast<DWORD>(GetWindowLongPtrW(window_handle_, GWL_STYLE));
  DWORD cur_ex =
      static_cast<DWORD>(GetWindowLongPtrW(window_handle_, GWL_EXSTYLE));
  DWORD want_st = 0;
  DWORD want_ex = 0;
  ComputeWmExemptStyles(cur_st, cur_ex, &want_st, &want_ex);
  if (cur_st != want_st || cur_ex != want_ex) {
    SetWindowLongPtrW(window_handle_, GWL_STYLE, static_cast<LONG_PTR>(want_st));
    SetWindowLongPtrW(window_handle_, GWL_EXSTYLE,
                      static_cast<LONG_PTR>(want_ex));
    changed = true;
  }
  if (changed) {
    SetWindowPos(window_handle_, nullptr, 0, 0, 0, 0,
                 SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE |
                     SWP_FRAMECHANGED);
    ApplyDwm(window_handle_, dark_mode_, !custom_maximized_);
  }
  in_wm_lock_ = false;
}

void Win32Window::FlushPendingResize(HWND hwnd) {
  if (!has_pending_resize_ || !hwnd) return;
  has_pending_resize_ = false;
  RECT cur{};
  if (GetWindowRect(hwnd, &cur) &&
      cur.left == pending_resize_rect_.left &&
      cur.top == pending_resize_rect_.top &&
      cur.right == pending_resize_rect_.right &&
      cur.bottom == pending_resize_rect_.bottom) {
    return;
  }
  SetWindowPos(hwnd, nullptr, pending_resize_rect_.left,
               pending_resize_rect_.top,
               pending_resize_rect_.right - pending_resize_rect_.left,
               pending_resize_rect_.bottom - pending_resize_rect_.top,
               SWP_NOZORDER | SWP_NOACTIVATE);
}

void Win32Window::ToggleMaximize() {
  if (!window_handle_) return;
  if (wm_managed_) {
    ShowWindow(window_handle_,
               IsZoomed(window_handle_) ? SW_RESTORE : SW_MAXIMIZE);
    return;
  }
  custom_maximized_ = !custom_maximized_;
  if (custom_maximized_) {
    if (GetWindowRect(window_handle_, &saved_restore_rect_)) {
      has_saved_rect_ = true;
    }
    RECT wa = MonitorWorkArea(window_handle_);
    ApplyDwm(window_handle_, dark_mode_, false);
    SetWindowPos(window_handle_, nullptr, wa.left, wa.top,
                 std::max(640L, wa.right - wa.left),
                 std::max(520L, wa.bottom - wa.top),
                 SWP_NOZORDER | SWP_FRAMECHANGED);
  } else {
    ApplyDwm(window_handle_, dark_mode_, true);
    if (has_saved_rect_) {
      double scale = DpiScale(window_handle_);
      LONG min_w = static_cast<LONG>(std::lround(460.0 * scale));
      LONG min_h = static_cast<LONG>(std::lround(560.0 * scale));
      SetWindowPos(
          window_handle_, nullptr, saved_restore_rect_.left,
          saved_restore_rect_.top,
          std::max(min_w, saved_restore_rect_.right - saved_restore_rect_.left),
          std::max(min_h, saved_restore_rect_.bottom - saved_restore_rect_.top),
          SWP_NOZORDER | SWP_FRAMECHANGED);
    }
  }
  RECT rect = GetClientArea();
  if (child_content_ != nullptr) {
    MoveWindow(child_content_, rect.left, rect.top, rect.right - rect.left,
               rect.bottom - rect.top, TRUE);
    UpdateWindow(child_content_);
  }
}

void Win32Window::ApplyWmModeStyles(bool show_toggle) {
  if (!window_handle_) return;
  if (show_toggle) {
    ShowWindow(window_handle_, SW_HIDE);
  }
  DWORD cur_st = static_cast<DWORD>(GetWindowLongPtrW(window_handle_, GWL_STYLE));
  DWORD cur_ex =
      static_cast<DWORD>(GetWindowLongPtrW(window_handle_, GWL_EXSTYLE));
  if (!wm_managed_) {
    if (IsZoomed(window_handle_)) {
      ShowWindow(window_handle_, SW_RESTORE);
    }
    HWND owner = EnsureOwnerWindow();
    if (owner) {
      SetWindowLongPtrW(window_handle_, GWLP_HWNDPARENT,
                        reinterpret_cast<LONG_PTR>(owner));
    }
    DWORD nst = 0;
    DWORD nex = 0;
    ComputeWmExemptStyles(cur_st, cur_ex, &nst, &nex);
    SetWindowLongPtrW(window_handle_, GWL_STYLE, static_cast<LONG_PTR>(nst));
    SetWindowLongPtrW(window_handle_, GWL_EXSTYLE, static_cast<LONG_PTR>(nex));
  } else {
    SetWindowLongPtrW(window_handle_, GWLP_HWNDPARENT, 0);
    DWORD nst = (cur_st & ~WS_CAPTION) | WS_THICKFRAME | WS_MINIMIZEBOX |
                WS_MAXIMIZEBOX | WS_SYSMENU;
    DWORD nex = (cur_ex & ~WS_EX_TOOLWINDOW) | WS_EX_APPWINDOW;
    SetWindowLongPtrW(window_handle_, GWL_STYLE, static_cast<LONG_PTR>(nst));
    SetWindowLongPtrW(window_handle_, GWL_EXSTYLE, static_cast<LONG_PTR>(nex));
  }
  ApplyDwm(window_handle_, dark_mode_, !custom_maximized_);
  SetWindowPos(window_handle_, nullptr, 0, 0, 0, 0,
               SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE |
                   SWP_FRAMECHANGED);
  if (show_toggle) {
    ShowWindow(window_handle_, SW_SHOW);
    SetForegroundWindow(window_handle_);
  }
}

void Win32Window::SetWmManaged(bool managed) {
  if (wm_managed_ == managed) return;
  wm_managed_ = managed;
  ApplyWmModeStyles(shown_once_);
}

void Win32Window::SetDarkTitle(bool dark) {
  dark_mode_ = dark;
  ApplyDwm(window_handle_, dark_mode_, !custom_maximized_);
}

void Win32Window::SetWindowTitle(const std::wstring& title) {
  if (window_handle_) {
    SetWindowTextW(window_handle_, title.c_str());
  }
}

std::optional<std::string> Win32Window::PickFileOrFolder(
    bool folder,
    const std::wstring& dialog_title,
    const std::vector<std::wstring>& extensions) {
  IFileOpenDialog* dialog = nullptr;
  HRESULT hr = CoCreateInstance(CLSID_FileOpenDialog, nullptr,
                                CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&dialog));
  if (FAILED(hr) || !dialog) return std::nullopt;

  DWORD opts = 0;
  if (SUCCEEDED(dialog->GetOptions(&opts))) {
    opts |= FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST;
    if (folder) opts |= FOS_PICKFOLDERS;
    dialog->SetOptions(opts);
  }
  if (!dialog_title.empty()) {
    dialog->SetTitle(dialog_title.c_str());
  }

  std::wstring spec;
  if (!folder && !extensions.empty()) {
    for (size_t i = 0; i < extensions.size(); ++i) {
      if (i > 0) spec += L";";
      spec += L"*." + extensions[i];
    }
    COMDLG_FILTERSPEC filters[2] = {
        {L"Supported Files", spec.c_str()},
        {L"All Files", L"*.*"},
    };
    dialog->SetFileTypes(2, filters);
  }

  std::optional<std::string> result;
  if (SUCCEEDED(dialog->Show(window_handle_))) {
    IShellItem* item = nullptr;
    if (SUCCEEDED(dialog->GetResult(&item)) && item) {
      PWSTR path = nullptr;
      if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &path)) && path) {
        result = WideToUtf8(std::wstring(path));
        CoTaskMemFree(path);
      }
      item->Release();
    }
  }
  dialog->Release();
  return result;
}

// static
LRESULT CALLBACK Win32Window::WndProc(HWND const window,
                                      UINT const message,
                                      WPARAM const wparam,
                                      LPARAM const lparam) noexcept {
  if (message == WM_NCCREATE) {
    auto window_struct = reinterpret_cast<CREATESTRUCT*>(lparam);
    SetWindowLongPtr(window, GWLP_USERDATA,
                     reinterpret_cast<LONG_PTR>(window_struct->lpCreateParams));
    auto that = static_cast<Win32Window*>(window_struct->lpCreateParams);
    EnableFullDpiSupportIfAvailable(window);
    that->window_handle_ = window;
  } else if (Win32Window* that = GetThisFromHandle(window)) {
    return that->MessageHandler(window, message, wparam, lparam);
  }
  return DefWindowProc(window, message, wparam, lparam);
}

LRESULT
Win32Window::MessageHandler(HWND hwnd,
                            UINT const message,
                            WPARAM const wparam,
                            LPARAM const lparam) noexcept {
  switch (message) {
    case WM_STYLECHANGING: {
      if (!wm_managed_ && lparam != 0 &&
          (static_cast<int>(wparam) == GWL_STYLE ||
           static_cast<int>(wparam) == GWL_EXSTYLE)) {
        auto* ss = reinterpret_cast<STYLESTRUCT*>(lparam);
        DWORD nst = 0;
        DWORD nex = 0;
        if (static_cast<int>(wparam) == GWL_STYLE) {
          ComputeWmExemptStyles(ss->styleNew, 0, &nst, &nex);
          ss->styleNew = nst;
        } else {
          ComputeWmExemptStyles(0, ss->styleNew, &nst, &nex);
          ss->styleNew = nex;
        }
      }
      break;
    }

    case WM_GETMINMAXINFO: {
      if (lparam != 0) {
        double scale = DpiScale(hwnd);
        RECT wa = MonitorWorkArea(hwnd);
        auto* mmi = reinterpret_cast<MINMAXINFO*>(lparam);
        mmi->ptMinTrackSize.x = static_cast<LONG>(std::lround(460.0 * scale));
        mmi->ptMinTrackSize.y = static_cast<LONG>(std::lround(560.0 * scale));
        mmi->ptMaxPosition.x = wa.left;
        mmi->ptMaxPosition.y = wa.top;
        mmi->ptMaxSize.x = std::max(640L, wa.right - wa.left);
        mmi->ptMaxSize.y = std::max(520L, wa.bottom - wa.top);
        return 0;
      }
      break;
    }

    case WM_NCHITTEST: {
      LRESULT hit = HitTestResizeBorder(hwnd, GET_X_LPARAM(lparam),
                                        GET_Y_LPARAM(lparam));
      if (hit != HTCLIENT) return hit;
      break;
    }

    case WM_SETCURSOR: {
      // Because WM-exempt windows strip WS_THICKFRAME, DefWindowProc won't draw resize arrows;
      // explicitly apply the matching directional cursor for edge/corner hover and active drag.
      const WPARAM hit =
          resizing_ ? resize_hit_ : static_cast<WPARAM>(LOWORD(lparam));
      if (LPWSTR cid = ResizeCursorForHit(hit); cid != nullptr) {
        SetCursor(LoadCursorW(nullptr, cid));
        return TRUE;
      }
      break;
    }

    case WM_NCLBUTTONDOWN: {
      if (!wm_managed_ && IsResizeHitCode(wparam)) {
        resizing_ = true;
        has_pending_resize_ = false;
        resize_hit_ = wparam;
        if (LPWSTR cid = ResizeCursorForHit(wparam); cid != nullptr) {
          SetCursor(LoadCursorW(nullptr, cid));
        }
        GetCursorPos(&resize_start_pt_);
        GetWindowRect(hwnd, &resize_start_rect_);
        pending_resize_rect_ = resize_start_rect_;
        SetCapture(hwnd);
        // Coalesce high-Hz mouse moves to clean 60Hz VSync-friendly flushes while Flutter predictively interpolates!
        SetTimer(hwnd, 101, 16, nullptr);
        return 0;
      }
      break;
    }

    case WM_MOUSEMOVE: {
      if (resizing_) {
        POINT pt{};
        if (GetCursorPos(&pt)) {
          const LONG dx = pt.x - resize_start_pt_.x;
          const LONG dy = pt.y - resize_start_pt_.y;
          const double scale = DpiScale(hwnd);
          const LONG min_w = static_cast<LONG>(std::lround(460.0 * scale));
          const LONG min_h = static_cast<LONG>(std::lround(560.0 * scale));

          LONG nl = resize_start_rect_.left;
          LONG nt = resize_start_rect_.top;
          LONG nr = resize_start_rect_.right;
          LONG nb = resize_start_rect_.bottom;

          if (resize_hit_ == HTLEFT || resize_hit_ == HTTOPLEFT ||
              resize_hit_ == HTBOTTOMLEFT) {
            nl = std::min(resize_start_rect_.right - min_w,
                          resize_start_rect_.left + dx);
          }
          if (resize_hit_ == HTRIGHT || resize_hit_ == HTTOPRIGHT ||
              resize_hit_ == HTBOTTOMRIGHT) {
            nr = std::max(resize_start_rect_.left + min_w,
                          resize_start_rect_.right + dx);
          }
          if (resize_hit_ == HTTOP || resize_hit_ == HTTOPLEFT ||
              resize_hit_ == HTTOPRIGHT) {
            nt = std::min(resize_start_rect_.bottom - min_h,
                          resize_start_rect_.top + dy);
          }
          if (resize_hit_ == HTBOTTOM || resize_hit_ == HTBOTTOMLEFT ||
              resize_hit_ == HTBOTTOMRIGHT) {
            nb = std::max(resize_start_rect_.top + min_h,
                          resize_start_rect_.bottom + dy);
          }
          pending_resize_rect_ = RECT{nl, nt, nr, nb};
          has_pending_resize_ = true;
        }
        return 0;
      }
      break;
    }

    case WM_TIMER: {
      if (wparam == 101 && resizing_) {
        FlushPendingResize(hwnd);
        return 0;
      }
      break;
    }

    case WM_LBUTTONUP:
    case WM_CANCELMODE:
    case WM_CAPTURECHANGED: {
      if (resizing_) {
        KillTimer(hwnd, 101);
        FlushPendingResize(hwnd);
        resizing_ = false;
        resize_hit_ = HTNOWHERE;
        if (GetCapture() == hwnd) {
          ReleaseCapture();
        }
        RECT rect = GetClientArea();
        if (child_content_ != nullptr) {
          MoveWindow(child_content_, rect.left, rect.top, rect.right - rect.left,
                     rect.bottom - rect.top, TRUE);
          UpdateWindow(child_content_);
        }
        return 0;
      }
      break;
    }

    case WM_EXITSIZEMOVE: {
      RECT rect = GetClientArea();
      if (child_content_ != nullptr) {
        MoveWindow(child_content_, rect.left, rect.top, rect.right - rect.left,
                   rect.bottom - rect.top, TRUE);
        UpdateWindow(child_content_);
      }
      return 0;
    }

    case WM_SYSCOMMAND: {
      if (!wm_managed_) {
        WPARAM cmd = wparam & 0xFFF0;
        if (cmd == SC_MINIMIZE) {
          EnsureWmExemptLocked();
        } else if (cmd == SC_MAXIMIZE) {
          return 0;
        }
      }
      break;
    }

    case WM_SHOWWINDOW: {
      if (!wm_managed_ && wparam == TRUE) {
        EnsureWmExemptLocked();
      }
      break;
    }

    case WM_DESTROY:
      window_handle_ = nullptr;
      Destroy();
      if (quit_on_close_) {
        PostQuitMessage(0);
      }
      return 0;

    case WM_DPICHANGED: {
      auto* nr = reinterpret_cast<RECT*>(lparam);
      SetWindowPos(hwnd, nullptr, nr->left, nr->top, nr->right - nr->left,
                   nr->bottom - nr->top, SWP_NOZORDER | SWP_NOACTIVATE);
      return 0;
    }

    case WM_SIZE: {
      if (!wm_managed_ && wparam == SIZE_RESTORED) {
        EnsureWmExemptLocked();
      }
      RECT rect = GetClientArea();
      if (child_content_ != nullptr) {
        // Avoid synchronous GDI repaint stall during active edge-drag; final repaint runs on WM_LBUTTONUP/WM_EXITSIZEMOVE!
        MoveWindow(child_content_, rect.left, rect.top, rect.right - rect.left,
                   rect.bottom - rect.top, resizing_ ? FALSE : TRUE);
      }
      return 0;
    }

    case WM_ACTIVATE: {
      if (LOWORD(wparam) != WA_INACTIVE) {
        if (!wm_managed_ && !IsIconic(hwnd)) {
          EnsureWmExemptLocked();
        }
        if (child_content_ != nullptr) {
          SetFocus(child_content_);
        }
      }
      return 0;
    }
  }

  return DefWindowProc(window_handle_, message, wparam, lparam);
}

LRESULT Win32Window::HitTestResizeBorder(HWND const hwnd,
                                         int screen_x,
                                         int screen_y) const {
  if (!hwnd || custom_maximized_ || IsZoomed(hwnd)) return HTCLIENT;
  RECT r{};
  if (!GetWindowRect(hwnd, &r)) return HTCLIENT;
  double scale = DpiScale(hwnd);
  int b = std::max(7, static_cast<int>(std::lround(8.0 * scale)));
  int corner = std::max(13, static_cast<int>(std::lround(14.0 * scale)));
  int btn_guard = static_cast<int>(std::lround(136.0 * scale));

  bool on_l = screen_x >= r.left && screen_x < r.left + b;
  bool on_r = screen_x <= r.right && screen_x > r.right - b;
  bool on_t = screen_y >= r.top && screen_y < r.top + b;
  bool on_b = screen_y <= r.bottom && screen_y > r.bottom - b;

  if (screen_x < r.left + corner && screen_y < r.top + corner) return HTTOPLEFT;
  if (screen_x < r.left + corner && screen_y > r.bottom - corner) {
    return HTBOTTOMLEFT;
  }
  if (screen_x > r.right - corner && screen_y > r.bottom - corner) {
    return HTBOTTOMRIGHT;
  }
  if (on_r && on_t) return HTTOPRIGHT;
  if (on_l) return HTLEFT;
  if (on_r) return HTRIGHT;
  if (on_b) return HTBOTTOM;
  if (on_t && screen_x < r.right - btn_guard) return HTTOP;
  return HTCLIENT;
}

// static
LRESULT CALLBACK Win32Window::ChildSubclassProc(HWND const child,
                                                UINT const message,
                                                WPARAM const wparam,
                                                LPARAM const lparam) noexcept {
  auto* host =
      reinterpret_cast<Win32Window*>(GetPropW(child, kChildHostProp));
  if (host) {
    if (message == WM_NCHITTEST && host->window_handle_) {
      int sx = GET_X_LPARAM(lparam);
      int sy = GET_Y_LPARAM(lparam);
      if (host->HitTestResizeBorder(host->window_handle_, sx, sy) != HTCLIENT) {
        // Yield the outer resize border to the parent Win32Window so edge resize & cursors work!
        return HTTRANSPARENT;
      }
    }
    if (host->orig_child_wndproc_) {
      return CallWindowProcW(host->orig_child_wndproc_, child, message, wparam,
                             lparam);
    }
  }
  return DefWindowProcW(child, message, wparam, lparam);
}

void Win32Window::Destroy() {
  if (child_content_ && orig_child_wndproc_) {
    SetWindowLongPtrW(child_content_, GWLP_WNDPROC,
                      reinterpret_cast<LONG_PTR>(orig_child_wndproc_));
    RemovePropW(child_content_, kChildHostProp);
    orig_child_wndproc_ = nullptr;
  }
  OnDestroy();
  if (window_handle_) {
    DestroyWindow(window_handle_);
    window_handle_ = nullptr;
  }
  if (owner_handle_) {
    DestroyWindow(owner_handle_);
    owner_handle_ = nullptr;
  }
  if (g_active_window_count == 0) {
    WindowClassRegistrar::GetInstance()->UnregisterWindowClass();
  }
}

Win32Window* Win32Window::GetThisFromHandle(HWND const window) noexcept {
  return reinterpret_cast<Win32Window*>(
      GetWindowLongPtr(window, GWLP_USERDATA));
}

void Win32Window::SetChildContent(HWND content) {
  child_content_ = content;
  SetParent(content, window_handle_);
  if (content && !orig_child_wndproc_) {
    SetPropW(content, kChildHostProp, reinterpret_cast<HANDLE>(this));
    orig_child_wndproc_ = reinterpret_cast<WNDPROC>(SetWindowLongPtrW(
        content, GWLP_WNDPROC,
        reinterpret_cast<LONG_PTR>(&Win32Window::ChildSubclassProc)));
  }
  RECT frame = GetClientArea();
  MoveWindow(content, frame.left, frame.top, frame.right - frame.left,
             frame.bottom - frame.top, true);
  SetFocus(child_content_);
}

RECT Win32Window::GetClientArea() {
  RECT frame{};
  GetClientRect(window_handle_, &frame);
  return frame;
}

HWND Win32Window::GetHandle() { return window_handle_; }

void Win32Window::SetQuitOnClose(bool quit_on_close) {
  quit_on_close_ = quit_on_close;
}

bool Win32Window::OnCreate() { return true; }

void Win32Window::OnDestroy() {}
