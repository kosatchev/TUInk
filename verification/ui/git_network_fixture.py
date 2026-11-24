#!/usr/bin/env python3
"""Private smart HTTPS and SSH Git servers; never contacts or configures a user's account."""
import argparse
import base64
import http.server
import json
import os
from pathlib import Path
import signal
import socket
import ssl
import subprocess
import threading
import shlex

USER = "fixture-user"
PASSWORD = "fixture-network-password-25"


class GitFixtures:
    def __init__(self, root, ssh=False):
        self.root = Path(root).resolve()
        self.root.mkdir(parents=True, exist_ok=True)
        self.stop = threading.Event()
        self.children = []
        self.transports = []
        self.channels = []
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.update(HOME=str(self.root / "server-home"), GIT_CONFIG_NOSYSTEM="1")
        Path(self.env["HOME"]).mkdir(exist_ok=True)
        self.bare = self.root / "server.git"
        if not self.bare.exists():
            self.git("init", "--bare", "--initial-branch=main", str(self.bare))
        self.git("--git-dir=" + str(self.bare), "config", "http.receivepack", "true")
        self.cert, self.key = self.root / "server-cert.pem", self.root / "server-key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2",
                        "-keyout", str(self.key), "-out", str(self.cert), "-subj", "/CN=localhost",
                        "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1"],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.key.chmod(0o600)
        fixture = self
        backend = Path(self.git("--exec-path").decode().strip()) / "git-http-backend"

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            def log_message(self, *args):
                pass
            def do_GET(self):
                self.request_git()
            def do_POST(self):
                self.request_git()
            def request_git(self):
                expected = "Basic " + base64.b64encode((USER + ":" + PASSWORD).encode()).decode()
                if self.headers.get("Authorization") != expected:
                    self.send_response(401)
                    self.send_header("WWW-Authenticate", 'Basic realm="Private Git fixture"')
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return
                path, _, query = self.path.partition("?")
                if not path.startswith("/server.git/"):
                    self.send_error(404)
                    return
                length = int(self.headers.get("Content-Length", "0"))
                if length > 20 * 1024 * 1024:
                    self.send_error(413)
                    return
                body = self.rfile.read(length)
                env = dict(fixture.env, GIT_PROJECT_ROOT=str(fixture.root), GIT_HTTP_EXPORT_ALL="1",
                           PATH_INFO=path, REQUEST_METHOD=self.command, QUERY_STRING=query,
                           CONTENT_TYPE=self.headers.get("Content-Type", ""), CONTENT_LENGTH=str(length),
                           REMOTE_USER=USER, SERVER_PROTOCOL="HTTP/1.1")
                child = subprocess.Popen([str(backend)], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                fixture.children.append(child)
                output, _ = child.communicate(body, timeout=30)
                header, separator, payload = output.partition(b"\r\n\r\n")
                if not separator:
                    header, _, payload = output.partition(b"\n\n")
                fields = [line.decode().split(":", 1) for line in header.splitlines() if b":" in line]
                status = next((int(v.strip().split()[0]) for k, v in fields if k.lower() == "status"), 200)
                self.send_response(status)
                for key, value in fields:
                    if key.lower() not in ("status", "content-length", "connection"):
                        self.send_header(key, value.strip())
                self.send_header("Content-Length", str(len(payload)))
                self.send_header("Connection", "close")
                self.end_headers()
                try:
                    self.wfile.write(payload)
                except (BrokenPipeError, ConnectionResetError):
                    pass

        self.http = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(str(self.cert), str(self.key))
        self.http.socket = tls.wrap_socket(self.http.socket, server_side=True)
        threading.Thread(target=self.http.serve_forever, daemon=True).start()
        self.info = {"https": "https://localhost:" + str(self.http.server_port) + "/server.git",
                     "ca": str(self.cert), "bare": str(self.bare), "user": USER}
        if ssh:
            self.start_ssh()

    def git(self, *args):
        return subprocess.run(["git", *args], env=self.env, cwd=self.root, check=True,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20).stdout

    def start_ssh(self):
        import paramiko
        self.ssh = socket.socket()
        self.ssh.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.ssh.bind(("127.0.0.1", 0))
        self.ssh.listen(8)
        self.ssh.settimeout(0.25)
        host = paramiko.RSAKey.generate(2048)
        known = self.root / "known_hosts"
        known.write_text("[127.0.0.1]:" + str(self.ssh.getsockname()[1]) + " " + host.get_name() + " " + host.get_base64() + "\n")
        self.info.update(ssh="ssh://" + USER + "@127.0.0.1:" + str(self.ssh.getsockname()[1]) + "/server.git", known_hosts=str(known))
        fixture = self

        class Server(paramiko.ServerInterface):
            def get_allowed_auths(self, username):
                return "publickey,password"
            def check_auth_publickey(self, username, key):
                pub = fixture.root / "client.pub"
                return paramiko.AUTH_SUCCESSFUL if username == USER and pub.exists() and key.get_base64() == pub.read_text().split()[1] else paramiko.AUTH_FAILED
            def check_auth_password(self, username, password):
                return paramiko.AUTH_SUCCESSFUL if username == USER and password == PASSWORD else paramiko.AUTH_FAILED
            def check_channel_request(self, kind, channel_id):
                return paramiko.OPEN_SUCCEEDED if kind == "session" else paramiko.OPEN_FAILED_ADMINISTRATIVELY_PROHIBITED
            def check_channel_exec_request(self, channel, command):
                args = shlex.split(command.decode())
                if len(args) != 2 or args[0] not in ("git-upload-pack", "git-receive-pack") or args[1] not in ("/server.git", "server.git"):
                    return False
                child = subprocess.Popen([args[0], str(fixture.bare)], env=fixture.env,
                                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                fixture.children.append(child)
                def upload():
                    try:
                        while data := channel.recv(32768):
                            child.stdin.write(data)
                            child.stdin.flush()
                    except (OSError, EOFError):
                        pass
                    finally:
                        child.stdin.close()
                def download():
                    try:
                        while data := child.stdout.read1(32768):
                            channel.sendall(data)
                        error = child.stderr.read()
                        if error:
                            channel.send_stderr(error)
                        code = child.wait(30)
                        channel.send_exit_status(code)
                        channel.shutdown_write()
                    except (OSError, EOFError, subprocess.TimeoutExpired):
                        child.kill()
                    finally:
                        channel.close()
                threading.Thread(target=upload, daemon=True).start()
                threading.Thread(target=download, daemon=True).start()
                return True
        def accept():
            while not self.stop.is_set():
                try:
                    client, _ = self.ssh.accept()
                except socket.timeout:
                    continue
                except OSError:
                    break
                def connect(client):
                    transport = paramiko.Transport(client)
                    self.transports.append(transport)
                    transport.add_server_key(host)
                    try:
                        transport.start_server(server=Server())
                        while transport.is_active() and not self.stop.wait(0.1):
                            channel=transport.accept(0.1)
                            if channel is not None:self.channels.append(channel)
                    except (EOFError, OSError, paramiko.SSHException):
                        pass
                    finally:
                        transport.close()
                threading.Thread(target=connect, args=(client,), daemon=True).start()
        threading.Thread(target=accept, daemon=True).start()

    def close(self):
        self.stop.set()
        self.http.shutdown()
        self.http.server_close()
        if hasattr(self, "ssh"):
            self.ssh.close()
        for transport in self.transports:
            transport.close()
        for child in self.children:
            if child.poll() is None:
                child.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--ssh", action="store_true")
    args = parser.parse_args()
    fixture = GitFixtures(args.root, args.ssh)
    signal.signal(signal.SIGTERM, lambda *_: fixture.stop.set())
    signal.signal(signal.SIGINT, lambda *_: fixture.stop.set())
    print(json.dumps(fixture.info), flush=True)
    try:
        fixture.stop.wait()
    finally:
        fixture.close()


if __name__ == "__main__":
    main()
