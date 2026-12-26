"""JSON output, stable exit codes and exact option names."""
import argparse
import json
import os

from common import Problem


class Parser(argparse.ArgumentParser):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs, allow_abbrev=False)

    def error(self, message):
        raise Problem("usage", message=message)


def execute(tool, parse, run):
    schema = tool + "/1"
    try:
        args = parse()
        result = run(args)
    except Problem as err:
        error = err.detail
    except OSError as err:
        error = {
            "code": "filesystem_error",
            "errno": err.errno,
            "file": str(err.filename),
            "message": err.strerror,
        }
    except (KeyError, TypeError, IndexError, AttributeError, ValueError, RecursionError) as err:
        if os.environ.get("MCTOOLS_DEBUG"):
            raise
        error = {"code": "invalid_metadata", "type": type(err).__name__}
    else:
        if tool == "mcget" and args.op == "add" and not result["applied"]:
            print(
                json.dumps(
                    {
                        "ok": False,
                        "schema": schema,
                        "op": args.op,
                        **result,
                        "error": {"code": "review_required"},
                    },
                    ensure_ascii=False,
                    separators=(",", ":"),
                )
            )
            return 4
        print(
            json.dumps(
                {"ok": True, "schema": schema, "op": args.op, **result},
                ensure_ascii=False,
                separators=(",", ":"),
            )
        )
        return 0
    print(
        json.dumps(
            {"ok": False, "schema": schema, "error": error}, ensure_ascii=False, separators=(",", ":")
        )
    )
    return (
        3
        if error["code"] in ("network_unavailable", "network_timeout", "http_error", "rate_limited")
        else 2
    )
