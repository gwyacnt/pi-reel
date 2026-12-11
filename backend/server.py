"""Serve a shuffled catalog and stream clips from one configured directory."""

import argparse
import hashlib
import json
import mimetypes
import os
from pathlib import Path
import random
import re
import stat
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

VIDEO_EXTENSIONS = {".mp4", ".m4v", ".webm", ".mkv", ".mov", ".3gp"}


def scan(root):
    clips = {}
    for directory, _, filenames in os.walk(root):
        for filename in filenames:
            path = Path(directory) / filename
            if (path.suffix.lower() not in VIDEO_EXTENSIONS
                    or path.is_symlink() or not path.is_file()):
                continue
            relative = path.relative_to(root)
            identifier = hashlib.sha256(os.fsencode(relative)).hexdigest()
            clips[identifier] = relative
    return clips


def byte_range(header, size):
    if header is None:
        return 0, size - 1
    match = re.fullmatch(r"bytes=([0-9]{0,20})-([0-9]{0,20})", header)
    if not match or size == 0:
        raise ValueError
    start, end = match.groups()
    if start:
        first = int(start)
        last = min(int(end), size - 1) if end else size - 1
    elif end and int(end):
        first, last = max(0, size - int(end)), size - 1
    else:
        raise ValueError
    if first > last:
        raise ValueError
    return first, last


def open_clip(root, relative):
    # Open each component relative to its parent without following symlinks.
    directory = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for component in relative.parts[:-1]:
            child = os.open(component, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                            dir_fd=directory)
            os.close(directory)
            directory = child
        fd = os.open(relative.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK,
                     dir_fd=directory)
        try:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                raise OSError("Clip is no longer a regular file")
            return os.fdopen(fd, "rb")
        except OSError:
            os.close(fd)
            raise
    finally:
        os.close(directory)


class Library:
    def __init__(self, name, root):
        self.name = name
        self.root = root
        self.clips = scan(root)


class ClipServer(ThreadingHTTPServer):
    def __init__(self, address, libraries):
        self.libraries = libraries
        self.default = next(iter(libraries.values()))
        super().__init__(address, Handler)


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.respond(send_body=True)

    def do_HEAD(self):
        self.respond(send_body=False)

    def respond(self, send_body):
        path = urlsplit(self.path).path
        parts = path.split("/")
        if path == "/api/profiles":
            self.send_json([
                {"id": identifier, "name": library.name}
                for identifier, library in self.server.libraries.items()
            ], send_body)
            return
        if path == "/api/clips":
            self.send_catalog(self.server.default, send_body)
            return
        if len(parts) == 5 and parts[1:3] == ["api", "profiles"] and parts[4] == "clips":
            library = self.server.libraries.get(parts[3])
            if library is None:
                self.send_error(404)
            else:
                self.send_catalog(library, send_body)
            return
        if len(parts) == 3 and parts[1] == "media":
            library = self.server.default
        elif len(parts) == 4 and parts[1] == "media":
            library = self.server.libraries.get(parts[2])
        else:
            library = None
        relative = library.clips.get(parts[-1]) if library else None
        if relative is None:
            self.send_error(404)
            return
        try:
            stream = open_clip(library.root, relative)
        except OSError:
            self.send_error(404)
            return
        with stream:
            size = os.fstat(stream.fileno()).st_size
            self.stream_clip(stream, relative, size, send_body)

    def send_catalog(self, library, send_body):
        library.clips = clips = scan(library.root)
        order = list(clips.items())
        random.shuffle(order)
        self.send_json([
            {"id": identifier, "title": relative.stem}
            for identifier, relative in order
        ], send_body)

    def send_json(self, value, send_body):
        body = json.dumps(value).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if send_body:
            self.wfile.write(body)

    def stream_clip(self, stream, relative, size, send_body):
        requested = self.headers.get("Range")
        try:
            first, last = byte_range(requested, size)
        except ValueError:
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{size}")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        remaining = last - first + 1
        self.send_response(206 if requested else 200)
        self.send_header("Content-Type", mimetypes.guess_type(relative.name)[0]
                         or "application/octet-stream")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(remaining))
        if requested:
            self.send_header("Content-Range", f"bytes {first}-{last}/{size}")
        self.end_headers()
        if send_body:
            stream.seek(first)
            try:
                while remaining and (chunk := stream.read(min(remaining, 256 * 1024))):
                    self.wfile.write(chunk)
                    remaining -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass


def load_libraries(config, directory):
    profiles = config.get("profiles")
    if profiles is None:
        profiles = [{"id": "default", "name": "Library", "path": config["media_root"]}]
    if not isinstance(profiles, list) or not profiles:
        raise ValueError("profiles must be a non-empty list")
    libraries = {}
    for profile in profiles:
        if not isinstance(profile, dict):
            raise ValueError("Each profile must be an object")
        identifier = profile["id"]
        name = profile["name"]
        if not isinstance(identifier, str) or not re.fullmatch(r"[a-z0-9_-]+", identifier):
            raise ValueError("Profile IDs must use lowercase letters, digits, underscores or hyphens")
        if identifier in libraries:
            raise ValueError(f"Duplicate profile ID: {identifier}")
        if not isinstance(name, str) or not name.strip():
            raise ValueError(f"Profile {identifier} needs a name")
        root = (directory / Path(profile["path"]).expanduser()).resolve(strict=True)
        if not root.is_dir():
            raise ValueError(f"{root} is not a directory")
        libraries[identifier] = Library(name.strip(), root)
    return libraries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=Path("config.json"))
    args = parser.parse_args()
    try:
        config = json.loads(args.config.read_text(encoding="utf-8"))
        libraries = load_libraries(config, args.config.parent)
        server = ClipServer((config.get("host", "0.0.0.0"), config.get("port", 8787)), libraries)
    except (OSError, KeyError, TypeError, ValueError) as error:
        parser.error(str(error))
    print(f"Serving {len(libraries)} profile(s) on {server.server_address}", flush=True)
    with server:
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
