"""Synthetic OData and OAuth fixtures. Run in separate service processes."""
from datetime import date, timedelta
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock
from urllib.parse import parse_qs, urlencode, unquote, urlsplit
import json
import os
import re
import sys

MODE = sys.argv[1] if __name__ == "__main__" else "odata"
TOKEN = "synthetic-demo-token"
COMPANY = "Synthetic Company"
PAGE_SIZE = int(os.getenv("MOCK_PAGE_SIZE", "1000"))
ERROR_STATUS = int(os.getenv("MOCK_ERROR_STATUS", "0"))
ERRORS_LEFT = int(os.getenv("MOCK_ERROR_COUNT", "0"))
PORT = int(os.getenv("MOCK_PORT", "8080"))
LOCK = Lock()
METRICS = dict(http_requests=0, source_records=0, bytes_transferred=0, pagination_requests=0)
FIELDS = {
    "LedgerEntries": {
        "EntryNo": "Int64", "PostingDate": "Date", "Amount": "Decimal",
        "AccountNo": "Int32", "VendorNo": "Int32", "DepartmentCode": "String", "Description": "String",
    },
    "Accounts": {"AccountNo": "Int32", "Name": "String"},
    "Vendors": {"VendorNo": "Int32", "Name": "String"},
    "Departments": {"DepartmentCode": "String", "Name": "String"},
}
SIZES = {"LedgerEntries": 100000, "Accounts": 250, "Vendors": 500, "Departments": 20}
OPERATORS = {
    "eq": lambda a, b: a == b, "gt": lambda a, b: a > b, "ge": lambda a, b: a >= b,
    "lt": lambda a, b: a < b, "le": lambda a, b: a <= b,
}


def records(entity):
    for number in range(1, SIZES[entity] + 1):
        if entity == "LedgerEntries":
            yield {
                "EntryNo": number,
                "PostingDate": (date(2023, 1, 1) + timedelta(days=(number - 1) % 1096)).isoformat(),
                "Amount": f"{Decimal((number * 173) % 2000000 - 650000).scaleb(-2):.2f}",
                "AccountNo": (number - 1) % 250 + 1,
                "VendorNo": None if number % 11 == 0 else (number - 1) % 500 + 1,
                "DepartmentCode": f"D{(number - 1) % 20 + 1:02}",
                "Description": None if number % 19 == 0 else f"Synthetic journal transaction {number:06}",
            }
        elif entity == "Departments":
            yield {"DepartmentCode": f"D{number:02}", "Name": f"Department {number:02}"}
        else:
            yield {entity[:-1] + "No": number, "Name": f"{entity[:-1]} {number:03}"}


def metadata():
    types, sets = [], []
    for entity, fields in FIELDS.items():
        properties = []
        for name, edm in fields.items():
            facets = ' Precision="18" Scale="2"' if edm == "Decimal" else ""
            nullable = entity == "LedgerEntries" and name in {"VendorNo", "Description"}
            properties.append(f'<Property Name="{name}" Type="Edm.{edm}" Nullable="{str(nullable).lower()}"{facets}/>')
        types.append(f'<EntityType Name="{entity}Type"><Key><PropertyRef Name="{next(iter(fields))}"/></Key>'
                     + "".join(properties) + "</EntityType>")
        sets.append(f'<EntitySet Name="{entity}" EntityType="Synthetic.{entity}Type"/>')
    return ('''<?xml version="1.0" encoding="UTF-8"?>
<edmx:Edmx xmlns:edmx="http://docs.oasis-open.org/odata/ns/edmx" Version="4.0"><edmx:DataServices>
<Schema xmlns="http://docs.oasis-open.org/odata/ns/edm" Namespace="Synthetic">'''
            + "".join(types) + '<EntityContainer Name="Pages">' + "".join(sets)
            + "</EntityContainer></Schema></edmx:DataServices></edmx:Edmx>").encode()


def predicates(entity, expression):
    result = []
    if not expression:
        return result
    for term in expression.split(" and "):
        match = re.fullmatch(r"([A-Za-z][A-Za-z0-9]*) (eq|gt|ge|lt|le) ([-0-9.]+)", term)
        if not match:
            raise ValueError("unsupported filter")
        name, operator, literal = match.groups()
        kind = FIELDS[entity].get(name)
        if kind == "Date":
            convert = date.fromisoformat
        elif kind in {"Decimal", "Int32", "Int64"}:
            convert = Decimal
        else:
            raise ValueError("unsupported field")
        result.append((name, OPERATORS[operator], convert, convert(literal)))
    return result


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status, body, content_type="application/json", retry=False):
        if not isinstance(body, bytes):
            body = json.dumps(body, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        if retry:
            self.send_header("Retry-After", "0")
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_POST(self):
        if MODE != "oauth" or urlsplit(self.path).path != "/token":
            self.reply(404, {})
            return
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 4096:
            self.reply(400, {})
            return
        form = parse_qs(self.rfile.read(length).decode())
        if any(form.get(key) != [value] for key, value in {
            "grant_type": "client_credentials", "client_id": "demo-client", "client_secret": "demo-secret",
            "scope": "https://api.businesscentral.dynamics.com/.default",
        }.items()):
            self.reply(401, {"error": "invalid_client"})
            return
        self.reply(200, {"access_token": TOKEN, "token_type": "Bearer", "expires_in": 600})

    def do_GET(self):
        global ERRORS_LEFT
        request = urlsplit(self.path)
        path = unquote(request.path)
        if path == "/health":
            self.reply(200, {"ok": True})
            return
        if MODE != "odata":
            self.reply(404, {})
            return
        if path == "/stats":
            with LOCK:
                snapshot = METRICS.copy()
            self.reply(200, snapshot)
            return
        if path.startswith("/protected/"):
            if self.headers.get("Authorization") != f"Bearer {TOKEN}":
                self.reply(401, {"error": "unauthorized"})
                return
            path = path.removeprefix("/protected")
        company_path = f"/odata/Company('{COMPANY}')/"
        if path in {"/odata/", company_path}:
            self.reply(200, {"@odata.context": "$metadata", "value": [
                {"name": name, "kind": "EntitySet", "url": name} for name in FIELDS]})
            return
        if path == "/odata/$metadata":
            self.reply(200, metadata(), "application/xml")
            return
        if path.startswith(company_path):
            entity = path.removeprefix(company_path)
        else:
            entity = path.removeprefix("/odata/")
        if entity not in FIELDS or not path.startswith("/odata/"):
            self.reply(404, {})
            return
        query = parse_qs(request.query)
        with LOCK:
            METRICS["http_requests"] += 1
            METRICS["pagination_requests"] += int("$skiptoken" in query)
            fail = ERROR_STATUS and ERRORS_LEFT > 0
            if fail:
                ERRORS_LEFT -= 1
        if fail:
            self.reply(ERROR_STATUS, {"error": "configured synthetic response"}, retry=ERROR_STATUS in {429, 503})
            return
        try:
            self.collection(entity, request.path, query)
        except (ValueError, ArithmeticError):
            self.reply(400, {"error": "invalid or unsupported query"})

    def collection(self, entity, path, query):
        if any(len(values) != 1 for values in query.values()) or query.keys() - {"$filter", "$select", "$top", "$skiptoken"}:
            raise ValueError()
        options = {name: values[0] for name, values in query.items()}
        selected = options.get("$select", ",".join(FIELDS[entity])).split(",")
        if not set(selected) <= FIELDS[entity].keys():
            raise ValueError()
        filters = predicates(entity, options.get("$filter"))
        cursor, remaining = map(int, options.get("$skiptoken", f'0:{options.get("$top", SIZES[entity])}').split(":"))
        if not 0 <= cursor <= SIZES[entity] or remaining < 0:
            raise ValueError()
        rows, next_cursor = [], None
        for index, row in enumerate(records(entity)):
            if index < cursor:
                continue
            if not all(row[name] is not None and op(convert(row[name]), target)
                       for name, op, convert, target in filters):
                continue
            if len(rows) == min(PAGE_SIZE, remaining):
                if remaining > len(rows):
                    next_cursor = index
                break
            rows.append({name: row[name] for name in selected})
        document = {"value": rows}
        if next_cursor is not None:
            options["$skiptoken"] = f"{next_cursor}:{remaining - len(rows)}"
            document["@odata.nextLink"] = path + "?" + urlencode(options)
        body = json.dumps(document, separators=(",", ":")).encode()
        with LOCK:
            METRICS["source_records"] += len(rows)
            METRICS["bytes_transferred"] += len(body)
        self.reply(200, body, "application/json;IEEE754Compatible=true")


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
