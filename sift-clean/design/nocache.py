# Local preview server that never lets the browser keep an old copy.
import functools, http.server, os
class H(http.server.SimpleHTTPRequestHandler):
    def send_head(self):
        del self.headers['If-Modified-Since']
        return super().send_head()
    def end_headers(self):
        self.send_header('Cache-Control', 'no-store')
        super().end_headers()
root = os.path.dirname(os.path.abspath(__file__))
http.server.ThreadingHTTPServer(('127.0.0.1', 5191), functools.partial(H, directory=root)).serve_forever()
