package de.fgna.pocketdev.preview

import de.fgna.pocketdev.ssh.RemoteShellCommand

/** An ephemeral Python process, controlled only by its own SSH channel's stdin. No installed daemon. */
internal object StaticPreviewServer {
    fun command(directory: String, lifetimeSeconds: Int = 3600): String =
        "python3 -u -c " + RemoteShellCommand.quote(script) + " " + RemoteShellCommand.quote(directory) + " $lifetimeSeconds"

    private val script = """
        import http.server, json, mimetypes, os, select, stat, sys, time, urllib.parse

        directory = os.path.abspath(sys.argv[1])
        if not directory.strip('/'):
            raise ValueError('select a website directory')
        root = os.open('/', os.O_RDONLY | os.O_DIRECTORY)
        for part in directory.split('/'):
            if part:
                child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=root)
                os.close(root)
                root = child
        forbidden = {'id_rsa', 'id_dsa', 'id_ecdsa', 'id_ed25519', 'credentials'}
        key_extensions = ('.key', '.pem', '.p12', '.pfx', '.keystore', '.jks', '.env')

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_HEAD(self):
                self.serve(False)

            def do_GET(self):
                self.serve(True)

            def serve(self, body):
                fd = None
                try:
                    path = urllib.parse.unquote(urllib.parse.urlsplit(self.path).path, errors='strict')
                    parts = [p for p in path.split('/') if p]
                    if any(p.startswith('.') or chr(92) in p or chr(0) in p or p.lower() in forbidden or p.lower().endswith(key_extensions) for p in parts):
                        raise ValueError('unpublishable path')
                    fd = os.dup(root)
                    for i, part in enumerate(parts):
                        flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                        if i < len(parts) - 1:
                            flags |= os.O_DIRECTORY
                        child = os.open(part, flags, dir_fd=fd)
                        os.close(fd)
                        fd = child
                    if stat.S_ISDIR(os.fstat(fd).st_mode):
                        child = os.open('index.html', os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
                        os.close(fd)
                        fd = child
                        parts.append('index.html')
                    info = os.fstat(fd)
                    if not stat.S_ISREG(info.st_mode):
                        raise ValueError('not a regular file')
                except (OSError, ValueError, UnicodeError):
                    if fd is not None:
                        os.close(fd)
                    self.send_error(404)
                    return
                with os.fdopen(fd, 'rb') as source:
                    self.send_response(200)
                    self.send_header('Content-Type', mimetypes.guess_type('/'.join(parts))[0] or 'application/octet-stream')
                    self.send_header('Content-Length', str(info.st_size))
                    self.send_header('Cache-Control', 'no-store')
                    self.end_headers()
                    if body:
                        while True:
                            chunk = source.read(65536)
                            if not chunk:
                                break
                            self.wfile.write(chunk)

        class Server(http.server.ThreadingHTTPServer):
            daemon_threads = True
            def get_request(self):
                connection, address = super().get_request()
                connection.settimeout(10)
                return connection, address
            def handle_error(self, *args):
                pass

        server = Server(('127.0.0.1', 0), Handler)
        server.timeout = 0.25
        print(json.dumps({'port': server.server_port, 'pid': os.getpid()}), flush=True)
        deadline = time.monotonic() + int(sys.argv[2])
        try:
            while time.monotonic() < deadline:
                # Data or EOF on this exact SSH channel is the stop signal.
                if select.select([0], [], [], 0)[0]:
                    break
                server.handle_request()
        finally:
            server.server_close()
            # Keep the root descriptor pinned until process exit, including daemon request threads.
    """.trimIndent()
}
