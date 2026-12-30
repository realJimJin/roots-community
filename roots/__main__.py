"""Loopback-only directory and operator CLI."""
import argparse
from contextlib import closing
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import secrets
from urllib.parse import parse_qs, urlsplit

from .core import (DuplicateSuggestion, connect, discover, request_correction, resolve_correction,
                   review, submit, withdraw)
from .operator import handle_command, register_commands
from .samples import sample_rows
from .views import about_page, intake_page, received, render

STATIC = Path(__file__).with_name("static")
ASSETS = {
    "/static/neighborhood.svg": ("neighborhood.svg", "image/svg+xml"),
    "/static/map.js": ("map.js", "text/javascript; charset=utf-8"),
    "/static/roots.css": ("roots.css", "text/css; charset=utf-8"),
}
POLICY = ("default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self'; "
          "form-action 'self'; frame-ancestors 'none'; base-uri 'none'")


def handler(dbpath):
    token = secrets.token_urlsafe(32)

    class Handler(BaseHTTPRequestHandler):
        def respond(self, body, status=200, mime="text/html; charset=utf-8"):
            body = body.encode()
            self.send_response(status)
            headers = {
                "Content-Type": mime, "Content-Length": str(len(body)),
                "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
                "Referrer-Policy": "same-origin", "Content-Security-Policy": POLICY,
                "Permissions-Policy": "geolocation=(), camera=(), microphone=()",
            }
            for name, value in headers.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def valid_host(self):
            return self.headers.get("Host") in (f"127.0.0.1:{self.server.server_port}",
                                                  f"localhost:{self.server.server_port}")

        def public_row(self, listing_id):
            with closing(connect(dbpath)) as db:
                return next((r for r in discover(db) if r["id"] == listing_id), None)

        def do_GET(self):
            if not self.valid_host():
                return self.send_error(403)
            try:
                path = urlsplit(self.path)
                args = parse_qs(path.query, max_num_fields=16)
            except ValueError:
                return self.send_error(400)

            def param(name, length=100):
                return args.get(name, [""])[0][:length]

            if path.path in ASSETS:
                filename, mime = ASSETS[path.path]
                return self.respond((STATIC / filename).read_text(encoding="utf-8"), mime=mime)
            if path.path == "/about":
                return self.respond(about_page())
            if path.path == "/submit":
                return self.respond(intake_page(token, "submit"))
            if path.path == "/correction":
                listing_id = param("id")
                row = self.public_row(listing_id)
                if not row:
                    return self.send_error(404)
                return self.respond(intake_page(token, "correction", listing_id, listing_name=row["name"]))
            if path.path not in ("/", "/export.json", "/sample"):
                return self.send_error(404)
            filters = dict(q=param("q", 150), category=param("category"),
                           town=param("town"), resource_type=param("resource_type"))
            sample = path.path == "/sample"
            if sample:
                rows = list(sample_rows(**filters))
            else:
                with closing(connect(dbpath)) as db:
                    rows = discover(db, **filters)
            if path.path == "/export.json":
                return self.respond(json.dumps(rows, ensure_ascii=False), mime="application/json")
            self.respond(render(rows, **filters, sample=sample, view=param("view")))

        def do_POST(self):
            if not self.valid_host():
                return self.send_error(403)
            origin = self.headers.get("Origin")
            if origin and origin != f"http://{self.headers.get('Host')}":
                return self.send_error(403)
            if self.path not in ("/submit", "/correction"):
                return self.send_error(404)
            if self.headers.get_content_type() != "application/x-www-form-urlencoded":
                return self.send_error(415)
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 16384:
                    raise ValueError()
                data = parse_qs(self.rfile.read(length).decode("utf-8"),
                                keep_blank_values=True, max_num_fields=12)
                if any(len(v) != 1 for v in data.values()):
                    raise ValueError()
                values = {k: v[0] for k, v in data.items()}
            except ValueError:
                return self.send_error(400)
            if not secrets.compare_digest(values.get("token", "").encode(), token.encode()):
                return self.send_error(403)
            try:
                with closing(connect(dbpath)) as db:
                    if self.path == "/submit":
                        submit(db, values)
                    else:
                        request_correction(db, values.get("id", ""), values.get("kind", ""),
                                           values.get("note", ""))
            except DuplicateSuggestion:
                # A public response must not disclose whether this name is pending.
                return self.respond(received(), 201)
            except ValueError as error:
                listing_id = values.get("id", "")[:100]
                name = ""
                if self.path == "/correction":
                    row = self.public_row(listing_id)
                    if not row:
                        return self.send_error(404)
                    name = row["name"]
                return self.respond(intake_page(token, self.path[1:], listing_id,
                                                str(error), values, name), 400)
            self.respond(received(), 201)

        def log_message(self, *args):
            pass  # Avoid retaining search terms and user input.

    return Handler


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", default="data/roots.sqlite")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("serve").add_argument("--port", type=int, default=8000)
    register_commands(sub)
    sub.add_parser("queue")
    sub.add_parser("corrections")
    sub.add_parser("resolve-correction").add_argument("id")
    sub.add_parser("submit").add_argument("json")
    command = sub.add_parser("review")
    command.add_argument("id")
    command.add_argument("json")
    sub.add_parser("withdraw").add_argument("id")
    sub.add_parser("export")
    args = parser.parse_args()
    Path(args.db).parent.mkdir(parents=True, exist_ok=True)
    try:
        with closing(connect(args.db)) as db:
            if handle_command(args, db):
                return
            if args.cmd == "serve":
                with HTTPServer(("127.0.0.1", args.port), handler(args.db)) as server:
                    print(f"ROOTs local preview: http://127.0.0.1:{server.server_port}", flush=True)
                    server.serve_forever()
            elif args.cmd == "queue":
                rows = db.execute("SELECT id,name,town,category,resource_type,status FROM listings ORDER BY name")
                print(json.dumps([dict(r) for r in rows], indent=2))
            elif args.cmd == "corrections":
                rows = db.execute("""SELECT * FROM corrections
                    ORDER BY CASE WHEN kind='removal' THEN 0 ELSE 1 END,received_on,id""")
                print(json.dumps([dict(r) for r in rows], indent=2))
            elif args.cmd == "resolve-correction":
                resolve_correction(db, args.id)
            elif args.cmd in ("submit", "review"):
                payload = json.loads(Path(args.json).read_text(encoding="utf-8"))
                if not isinstance(payload, dict):
                    raise ValueError("Supply a JSON object")
                if args.cmd == "submit":
                    print(submit(db, payload))
                else:
                    review(db, args.id, payload)
            elif args.cmd == "withdraw":
                withdraw(db, args.id)
            elif args.cmd == "export":
                print(json.dumps(discover(db), indent=2, ensure_ascii=False))
    except (ValueError, OSError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
