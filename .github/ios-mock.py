# سيرفر وهمي بنفس واجهة تطبيق الأندرويد لاختبار تطبيق الآيفون على المحاكي
import json, http.server, urllib.parse
PIN = "4321"
class H(http.server.BaseHTTPRequestHandler):
    def _j(self, code, o):
        b = json.dumps(o, ensure_ascii=False).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        u = urllib.parse.urlparse(self.path); q = dict(urllib.parse.parse_qsl(u.query))
        if q.get("pin") != PIN: return self._j(401, {"error": "pin"})
        if u.path == "/api/info":
            return self._j(200, {"name": "Pioneer HZ25 (شاشة السيارة)", "receive": "/storage/emulated/0/Download/Ibra APK Share/Received",
                "volumes": [{"title": "ذاكرة الجهاز", "path": "/storage/emulated/0", "kind": "internal", "free": 9_800_000_000, "total": 16_000_000_000},
                            {"title": "فلاش USB", "path": "/mnt/usb_storage/USB_DISK0", "kind": "usb", "free": 21_000_000_000, "total": 32_000_000_000}]})
        if u.path == "/api/list":
            return self._j(200, {"path": q["path"], "volume": "فلاش USB", "volumePath": "/mnt/usb_storage/USB_DISK0", "items": [
                {"name": "Songs", "path": q["path"] + "/Songs", "dir": True, "size": 0, "modified": 1765000000000},
                {"name": "رحلة البصرة.mp4", "path": q["path"] + "/v.mp4", "dir": False, "size": 262_000_000, "modified": 1765000000000},
                {"name": "photo.jpg", "path": q["path"] + "/p.jpg", "dir": False, "size": 2_400_000, "modified": 1765000000000}]})
        self._j(404, {"error": "nf"})
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(("127.0.0.1", 8080), H).serve_forever()
