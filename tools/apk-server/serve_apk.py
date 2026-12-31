# Simple local download server for CarTube APK.
# Run on your PC/laptop (same Wi-Fi as the car screen):  python serve_apk.py
import http.server, os, socket, socketserver, html

PORT = 8000
os.chdir(os.path.dirname(os.path.abspath(__file__)))

def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80)); return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"
    finally:
        s.close()

class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map,
                      ".apk": "application/vnd.android.package-archive"}

    def end_headers(self):
        if self.path.endswith(".apk"):
            self.send_header("Content-Disposition", 'attachment; filename="%s"' % os.path.basename(self.path))
        super().end_headers()

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            apks = sorted(f for f in os.listdir(".") if f.endswith(".apk"))
            links = "".join(
                '<a class="b" href="/%s">⬇ %s<br><small>%.1f MB</small></a>' % (html.escape(f), html.escape(f), os.path.getsize(f) / 1e6)
                for f in apks) or "<p>مفيش ملفات APK في الفولدر</p>"
            page = ("<!doctype html><html dir='rtl'><head><meta charset='utf-8'>"
                    "<meta name='viewport' content='width=device-width,initial-scale=1'><title>CarTube</title>"
                    "<style>body{background:#0f0f0f;color:#f1f1f1;font-family:sans-serif;text-align:center;padding:30px}"
                    ".b{display:block;background:#ff0033;color:#fff;text-decoration:none;font-size:22px;"
                    "padding:22px;margin:20px auto;max-width:420px;border-radius:14px}small{opacity:.8;font-size:14px}"
                    "p{color:#aaa}</style></head><body><h1>CarTube</h1>%s"
                    "<p>بعد التحميل افتح الملف من الإشعارات أو من مدير الملفات واضغط تثبيت.<br>"
                    "لو طلب إذن، فعّل \"مصادر غير معروفة\" من الإعدادات ← الأمان.</p></body></html>") % links
            data = page.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        super().do_GET()

socketserver.ThreadingTCPServer.allow_reuse_address = True
with socketserver.ThreadingTCPServer(("0.0.0.0", PORT), Handler) as httpd:
    print("=" * 50)
    print(" افتح المتصفح على الشاشة واكتب العنوان ده:")
    print(f"   http://{lan_ip()}:{PORT}")
    print(" (لازم الشاشة والكمبيوتر على نفس الواي فاي)")
    print(" اقفل السيرفر بـ Ctrl+C")
    print("=" * 50)
    httpd.serve_forever()
