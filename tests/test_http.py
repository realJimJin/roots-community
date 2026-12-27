import json
import tempfile
import threading
import unittest
from pathlib import Path
from datetime import date
from http.server import HTTPServer
from urllib.request import urlopen
from roots.core import connect, submit, review
from roots.__main__ import handler

class HTTPTest(unittest.TestCase):
    def test_public_projection_over_http(self):
        with tempfile.TemporaryDirectory() as d:
            path=str(Path(d)/"test.sqlite")
            db=connect(path)
            common=dict(category="Groceries",town="Boston",website="https://example.invalid",address="")
            i=submit(db,dict(common,name="Fixture approved"))
            submit(db,dict(common,name="Fixture pending"))
            review(db,i,dict(basis="explicit credible verification",source_url="https://example.invalid/source",checked_on=date.today().isoformat(),ownership_explicit=True,location_current=True,publication_permitted=True,address_public=True,reviewed_by_human=True,reviewer_note="PRIVATE FIXTURE NOTE"))
            db.close()
            server=HTTPServer(("127.0.0.1",0),handler(path))
            t=threading.Thread(target=server.serve_forever,daemon=True);t.start()
            try:
                base=f"http://127.0.0.1:{server.server_port}"
                with urlopen(base+"/?q=Fixture") as res:
                    body=res.read().decode()
                    self.assertEqual(res.headers["Cache-Control"],"no-store")
                    self.assertIn("Fixture approved",body)
                    self.assertNotIn("Fixture pending",body)
                    self.assertNotIn("PRIVATE FIXTURE NOTE",body)
                with urlopen(base+"/export.json") as res:
                    rows=json.load(res)
                    self.assertEqual(len(rows),1)
                    self.assertNotIn("reviewer_note",rows[0])
            finally:
                server.shutdown();server.server_close();t.join()
