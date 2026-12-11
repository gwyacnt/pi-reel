import json
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from server import ClipServer, load_libraries


class ClipServerTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        for folder in ("first", "second"):
            (self.root / folder / "nested").mkdir(parents=True)
            (self.root / folder / "nested" / "sample.mp4").write_bytes(folder.encode())
        self.start_server({
            "profiles": [
                {"id": "first", "name": "First", "path": "first"},
                {"id": "second", "name": "Second", "path": "second"},
            ]
        })

    def start_server(self, config):
        server = ClipServer(("127.0.0.1", 0), load_libraries(config, self.root))
        thread = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02})
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(server.shutdown)
        self.url = f"http://127.0.0.1:{server.server_port}"

    def get(self, path, headers=None):
        with urlopen(Request(self.url + path, headers=headers or {}), timeout=3) as response:
            return response.status, response.headers, response.read()

    def catalog(self, path):
        return json.loads(self.get(path)[2])

    def test_profiles_route_to_their_own_files(self):
        self.assertEqual(self.catalog("/api/profiles"), [
            {"id": "first", "name": "First"}, {"id": "second", "name": "Second"}
        ])
        first = self.catalog("/api/profiles/first/clips")
        self.assertEqual(first, self.catalog("/api/profiles/second/clips"))
        identifier = first[0]["id"]
        self.assertEqual(self.get("/media/first/" + identifier)[2], b"first")
        status, headers, body = self.get("/media/second/" + identifier, {"Range": "bytes=1-3"})
        self.assertEqual((status, headers["Content-Range"], body), (206, "bytes 1-3/6", b"eco"))

    def test_catalog_rescans_one_folder(self):
        (self.root / "second" / "new.webm").write_bytes(b"new")
        first = self.catalog("/api/profiles/first/clips")
        second = self.catalog("/api/profiles/second/clips")
        self.assertEqual({clip["title"] for clip in first}, {"sample"})
        self.assertEqual({clip["title"] for clip in second}, {"sample", "new"})
        identifier = next(clip["id"] for clip in second if clip["title"] == "new")
        with self.assertRaises(HTTPError) as error:
            self.get("/media/first/" + identifier)
        self.assertEqual(error.exception.code, 404)
        error.exception.close()

    def test_legacy_config_and_routes(self):
        self.start_server({"media_root": "first"})
        self.assertEqual(self.catalog("/api/profiles"), [{"id": "default", "name": "Library"}])
        identifier = self.catalog("/api/clips")[0]["id"]
        self.assertEqual(self.get("/media/" + identifier)[2], b"first")
