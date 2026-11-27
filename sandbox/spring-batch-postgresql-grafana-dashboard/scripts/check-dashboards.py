#!/usr/bin/env python3
#
# Copyright 2026-present the original author or authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
"""Checks the dashboards of grafana/dashboards against a running Grafana.

Every query of every panel is run through Grafana's own query API, the way the browser does it: the Grafana macros are
expanded, the data source credentials are used (so the read-only role is exercised too), and the dashboard variables are
replaced by real values, taken from the variable queries. The check fails if:

  - a query is rejected (syntax error, unknown column, missing permission, wrong result shape for the panel format...),
  - a query uses a variable that the dashboard does not define,
  - a link points to a dashboard that is not provisioned in Grafana, or sets a variable the target does not define.

It does not tell whether the results are right, nor how the panels look: it is a safety net for changing the queries.
With an empty job repository the queries are only checked for validity, as most of them return no rows.

Only the Python standard library is used. Run it from anywhere (Grafana and PostgreSQL must be running):

    python3 scripts/check-dashboards.py [--panel TITLE] [--var NAME=VALUE ...] [--verbose]
"""
import argparse
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

DEFAULT_DASHBOARDS = Path(__file__).resolve().parent.parent / "grafana" / "dashboards"

# Grafana replaces these in the browser, before the query is sent
BUILTIN_VARIABLES = {"__interval": "1m", "__interval_ms": "60000"}


class Grafana:

    def __init__(self, url, user, password):
        self.url = url.rstrip("/")
        self.authorization = "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()

    def request(self, method, path, body=None):
        request = urllib.request.Request(
            self.url + path, method=method, data=None if body is None else json.dumps(body).encode(),
            headers={"Content-Type": "application/json", "Authorization": self.authorization})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status, json.load(response)
        except urllib.error.HTTPError as error:
            if error.code in (401, 403):
                sys.exit(f"Grafana at {self.url} refused the credentials (HTTP {error.code}): see --user and --password.")
            return error.code, error.read().decode(errors="replace")
        except urllib.error.URLError as error:
            sys.exit(f"Cannot reach Grafana at {self.url} ({error.reason}). Is the stack running (docker compose up -d)?")

    def query(self, datasource, sql, query_format, time_from, time_to):
        """Returns (frames, error)."""
        body = {"from": time_from, "to": time_to, "queries": [{
            "refId": "A", "datasource": datasource, "rawSql": sql, "rawQuery": True, "editorMode": "code",
            "format": query_format, "intervalMs": 60000, "maxDataPoints": 500}]}
        status, payload = self.request("POST", "/api/ds/query", body)
        if status != 200:
            # Grafana answers HTTP 400 with the error of the query in the body
            try:
                return None, json.loads(payload)["results"]["A"]["error"]
            except (ValueError, KeyError, TypeError):
                return None, f"HTTP {status}: {str(payload)[:300]}"
        result = payload["results"]["A"]
        if "error" in result:
            return None, result["error"]
        return result.get("frames", []), None


def sql_quote(value):
    return "'" + str(value).replace("'", "''") + "'"


def options_of(frames):
    """The options of a query variable: the __value column if there is one, else the first column."""
    if not frames or not frames[0]["data"]["values"]:
        return []
    names = [field["name"] for field in frames[0]["schema"]["fields"]]
    column = names.index("__value") if "__value" in names else 0
    return [str(value) for value in frames[0]["data"]["values"][column]]


def resolve_variables(grafana, dashboard, overrides, args, problems):
    """Variable values as the UI would substitute them in the queries."""
    values = dict(BUILTIN_VARIABLES)
    notes = []
    for variable in dashboard["templating"]["list"]:
        name = variable["name"]
        if variable["type"] == "query":
            frames, error = grafana.query(variable["datasource"], variable["query"], "table", args.time_from, args.time_to)
            if error:
                problems.append(f"variable {name}: {error}")
                continue
            options = options_of(frames)
        elif variable["type"] == "custom":
            options = [str(option["value"]) for option in variable.get("options", [])]
        else:
            problems.append(f"variable {name}: unsupported type '{variable['type']}'")
            continue
        multi = variable.get("multi", False) or variable.get("includeAll", False)

        if name in overrides:
            chosen = [v for v in overrides[name].split(",") if v]
        else:
            current = variable.get("current", {}).get("value")
            if multi and variable.get("includeAll") and current in (None, ["$__all"], "$__all"):
                chosen = options  # "All"
            elif current not in (None, "", [], ["$__all"], "$__all"):
                chosen = current if isinstance(current, list) else [current]
            else:
                chosen = options[:1]
        # What Grafana does for SQL data sources: multi-value variables are quoted and comma separated
        if multi:
            values[name] = ",".join(sql_quote(v) for v in chosen) if chosen else "''"
        else:
            values[name] = str(chosen[0]) if chosen else "NULL"
        shown = values[name] if len(values[name]) < 70 else values[name][:67] + "..."
        notes.append(f"{name} = {shown}" + ("" if options else "  (no option: empty job repository?)"))
    return values, notes


def interpolate(sql, values):
    def replace(match):
        return values.get(match.group(1) or match.group(2), match.group(0))
    return re.sub(r"\$\{(\w+)(?::\w+)?\}|\$(\w+)", replace, sql)


def unknown_variables(sql):
    """What still looks like a variable once the known ones are replaced: Grafana macros ($__xxx) are left alone."""
    return sorted(set(re.findall(r"\$(?!__)(\w+)", sql)))


def format_value(value, field_type):
    if field_type == "time" and isinstance(value, (int, float)):
        return datetime.fromtimestamp(value / 1000, timezone.utc).strftime("%Y-%m-%d %H:%M:%S")
    if isinstance(value, float):
        return round(value, 2)
    if isinstance(value, str) and len(value) > 60:
        return value[:57] + "..."
    return value


def check_links(grafana, dashboards, problems):
    """Every /d/<uid> link must point to a provisioned dashboard and only set variables that this dashboard defines.
    Returns the number of links checked."""
    checked = 0
    for path, dashboard in dashboards.items():
        urls = [link["url"] for link in dashboard.get("links", []) if "url" in link]

        def collect(node):
            if isinstance(node, dict):
                if node.get("id") == "links" and isinstance(node.get("value"), list):
                    urls.extend(link["url"] for link in node["value"] if "url" in link)
                if isinstance(node.get("links"), list):
                    urls.extend(link["url"] for link in node["links"] if isinstance(link, dict) and "url" in link)
                for child in node.values():
                    collect(child)
            elif isinstance(node, list):
                for child in node:
                    collect(child)
        collect(dashboard["panels"])

        for url in sorted(set(urls)):
            match = re.match(r"/d/([\w-]+)(?:\?(.*))?$", url)
            if not match:
                continue
            uid, query_string = match.groups()
            checked += 1
            status, _ = grafana.request("GET", f"/api/dashboards/uid/{uid}")
            if status != 200:
                problems.append(f"{path.name}: link '{url}' points to dashboard '{uid}', which Grafana does not know")
                continue
            target = next((d for d in dashboards.values() if d["uid"] == uid), None)
            target_variables = {v["name"] for v in target["templating"]["list"]} if target else set()
            for parameter in urllib.parse.parse_qs(query_string or "", keep_blank_values=True):
                if parameter.startswith("var-") and target and parameter[4:] not in target_variables:
                    problems.append(f"{path.name}: link '{url}' sets variable '{parameter[4:]}', "
                                    f"which dashboard '{uid}' does not define")
    return checked


def main():
    parser = argparse.ArgumentParser(description="Checks the dashboards against a running Grafana.")
    parser.add_argument("--url", default=os.environ.get("GRAFANA_URL", "http://localhost:3000"))
    parser.add_argument("--user", default=os.environ.get("GRAFANA_USER", "admin"))
    parser.add_argument("--password", default=os.environ.get("GRAFANA_PASSWORD", "admin"))
    parser.add_argument("--dashboards", type=Path, default=DEFAULT_DASHBOARDS, help="directory of the dashboard JSON files")
    parser.add_argument("--from", dest="time_from", default="now-6h", help="start of the time range (default: now-6h)")
    parser.add_argument("--to", dest="time_to", default="now", help="end of the time range (default: now)")
    parser.add_argument("--var", action="append", default=[], metavar="NAME=VALUE",
                        help="value of a dashboard variable, instead of the default one (comma separated if multi-value)")
    parser.add_argument("--panel", help="only the panels whose title contains this text")
    parser.add_argument("-v", "--verbose", action="store_true", help="show the first rows of each result")
    args = parser.parse_args()
    overrides = dict(item.split("=", 1) for item in args.var)

    files = sorted(args.dashboards.glob("*.json"))
    if not files:
        sys.exit(f"No dashboard found in {args.dashboards}")
    dashboards = {path: json.loads(path.read_text()) for path in files}
    grafana = Grafana(args.url, args.user, args.password)

    problems, queries, empty = [], 0, 0

    datasources = {panel["datasource"]["uid"]: panel["datasource"] for d in dashboards.values() for panel in d["panels"]
                   if panel.get("datasource")}
    for uid in datasources:
        status, payload = grafana.request("GET", f"/api/datasources/uid/{uid}/health")
        healthy = status == 200 and isinstance(payload, dict) and payload.get("status") == "OK"
        print(f"data source '{uid}': {'OK' if healthy else 'NOT HEALTHY ' + str(payload)[:200]}")
        if not healthy:
            sys.exit(1)

    for path, dashboard in dashboards.items():
        panels = [panel for panel in dashboard["panels"]
                  if panel["type"] != "row" and (not args.panel or args.panel.lower() in panel["title"].lower())]
        if not panels:
            continue
        print(f"\n{dashboard['title']}  ({path.name})")
        values, notes = resolve_variables(grafana, dashboard, overrides, args, problems)
        for note in notes:
            print(f"  variable {note}")
        for panel in panels:
            for target in panel["targets"]:
                queries += 1
                sql = interpolate(target["rawSql"], values)
                leftovers = unknown_variables(sql)
                label = f"{panel['type']:<10} {panel['title']}"
                if leftovers:
                    problems.append(f"{dashboard['title']} / {panel['title']}: unknown variable(s) "
                                    + ", ".join("$" + v for v in leftovers))
                    print(f"  FAIL   {label}: unknown variable(s) " + ", ".join("$" + v for v in leftovers))
                    continue
                frames, error = grafana.query(target.get("datasource", panel["datasource"]), sql, target["format"],
                                              args.time_from, args.time_to)
                if error:
                    problems.append(f"{dashboard['title']} / {panel['title']}: {error}")
                    print(f"  FAIL   {label}: {error}")
                    continue
                rows = list(zip(*frames[0]["data"]["values"])) if frames and frames[0]["data"]["values"] else []
                empty += 0 if rows else 1
                print(f"  {'ok' if rows else 'empty':<6} {label}: {len(rows)} row(s)")
                if args.verbose and rows:
                    types = [field["type"] for field in frames[0]["schema"]["fields"]]
                    print("           " + ", ".join(field["name"] for field in frames[0]["schema"]["fields"]))
                    for row in rows[:3]:
                        print("           ", [format_value(v, t) for v, t in zip(row, types)])

    links = 0
    if not args.panel:
        links = check_links(grafana, dashboards, problems)

    print(f"\n{queries} queries run, {links} links checked, {len(problems)} problem(s), {empty} returned no rows"
          + (" (normal for panels about failures or running jobs when there is none)" if empty and not problems else ""))
    for problem in problems:
        print(f"  - {problem}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
