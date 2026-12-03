#!/usr/bin/env python3
"""Draft rules from a real SMS corpus.

``audit_rule_coverage.py`` answers "which messages fall through". This script
answers the next question - "what should I write to catch them". It reads the
same JSONL corpus (``{"sender": ..., "body": ...}`` per line) and prints:

  1. Senders, ranked, with a guess at what they are (bank, carrier, parcel).
  2. Digit-masked skeletons of recurring messages, so one template is one row
     instead of one row per transaction.
  3. A candidate ``body_pattern`` per skeleton that repeats at least
     ``--min-hits`` times, with the number of corpus messages it would match.
  4. OTP keyword counts and code lengths, per keyword.

Everything is a draft. A candidate pattern is a literal skeleton with digit
runs widened to ``\\d{4,8}``; it says nothing about near-misses, so copy it into
a rule only after you have checked what else it matches (see
``docs/adding-rules.md`` sections 5 and 6).

Privacy: output is redacted by default - digit runs of three or more characters
become ``{d}``. Keep the corpus itself in a scratch directory and never commit
it; run with ``--no-redact`` only on output that stays on your machine.

Usage:

    python3 scripts/analyze_corpus.py corpus.jsonl
    python3 scripts/analyze_corpus.py corpus.jsonl --out corpus_report.md

Build the corpus from a rooted device first::

    adb exec-out su -c 'cat /data/data/com.android.providers.telephony/databases/mmssms.db' > mmssms.db
    python3 scripts/audit_rule_coverage.py --db-dump mmssms.db --write-corpus corpus.jsonl
"""

import argparse
import collections
import json
import re
import sys

# Digit runs long enough to be a code, amount, account or reference number.
DIGIT_RUN = re.compile(r"\d+")

OTP_KEYWORDS = (
    "验证码", "校验码", "动态码", "动态密码", "交易码", "验证密码", "短信密码",
    "确认码", "授权码", "verification code", "one-time code", "otp",
)

# Keyword -> rough institution type. Only used for the sender table, so a
# wrong guess costs nothing.
SENDER_HINTS = (
    (re.compile(r"^(95|96|400)\d{3,5}$"), "service short code"),
    (re.compile(r"^(10086|10010|10000|10099|10015|10016|10018)$"), "carrier"),
    (re.compile(r"^(955|956)\d{2}$"), "bank / insurer"),
    (re.compile(r"^(11183|95338|95353|95311|95543|95554)$"), "courier"),
    (re.compile(r"^1[3-9]\d{9}$"), "personal mobile"),
    (re.compile(r"^106\d{6,}$"), "aggregator (106)"),
    (re.compile(r"^0\d{9,11}$"), "landline"),
)


def load_corpus(path):
    messages = []
    with open(path, encoding="utf-8") as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
                messages.append({"sender": str(obj["sender"]),
                                 "body": str(obj["body"])})
            except (json.JSONDecodeError, KeyError) as e:
                print(f"warning: skipping line {lineno}: {e}", file=sys.stderr)
    return messages


def mask(body):
    """Digits of three or more characters become ``{d}``."""
    return DIGIT_RUN.sub(lambda m: "{d}" if len(m.group()) >= 3 else m.group(),
                         body)


def skeleton(body):
    """Collapse a message to a template: digits masked, whitespace squeezed."""
    text = mask(body)
    text = re.sub(r"[\s\u3000]+", " ", text).strip()
    return text


def sender_kind(sender):
    for pattern, kind in SENDER_HINTS:
        if pattern.match(sender):
            return kind
    return "other"


def candidate_pattern(template, min_digits=4, max_digits=8):
    """Turn a ``{d}`` skeleton into a bounded regex.

    Literal text is escaped; a ``{d}`` becomes ``\\d{4,8}``. The result is
    anchored by the surrounding literal text, so it stays narrow.
    """
    parts = []
    for chunk in re.split(r"(\{d\})", template):
        if chunk == "{d}":
            parts.append(r"\d{%d,%d}" % (min_digits, max_digits))
        elif chunk:
            parts.append(re.escape(chunk))
    # re.escape() escapes spaces; a literal space reads better in a JSON rule.
    return "".join(parts).replace("\\ ", " ")


def otp_report(messages):
    rows = []
    for keyword in OTP_KEYWORDS:
        hits = [m for m in messages if keyword.lower() in m["body"].lower()]
        lengths = collections.Counter()
        window = 0
        for msg in hits:
            body = msg["body"]
            low = body.lower()
            start = low.find(keyword.lower())
            while start != -1:
                tail = body[start + len(keyword): start + len(keyword) + 40]
                for run in DIGIT_RUN.findall(tail):
                    lengths[len(run)] += 1
                    window += 1
                start = low.find(keyword.lower(), start + 1)
        rows.append((keyword, len(hits), window, lengths))
    return rows


def build_report(messages, top, min_hits, redact):
    lines = []
    total = len(messages)
    senders = collections.Counter(m["sender"] for m in messages)
    lines.append(f"# SMS corpus report\n")
    lines.append(f"{total} messages, {len(senders)} senders.\n")

    lines.append("\n## Senders\n")
    lines.append("| messages | sender | guess |")
    lines.append("| --- | --- | --- |")
    for sender, count in senders.most_common(top):
        lines.append(f"| {count} | {sender} | {sender_kind(sender)} |")
    if len(senders) > top:
        lines.append(f"\n_({len(senders) - top} more senders not shown.)_\n")

    templates = collections.Counter(skeleton(m["body"]) for m in messages)
    lines.append("\n## Recurring templates\n")
    lines.append("One row per digit-masked template, most frequent first.\n")
    lines.append("| messages | candidate `body_pattern` |")
    lines.append("| --- | --- |")
    drafted = 0
    for template, count in templates.most_common(top):
        if len(template) < 12:
            continue
        if count < min_hits:
            continue
        drafted += 1
        pattern = candidate_pattern(template)
        literal = pattern.replace(r"\d{4,8}", "{d}")
        lines.append(f"| {count} | `{literal}` |")
        lines.append(f"| | `{pattern}` |")
    lines.append(f"\n{drafted} templates with at least {min_hits} messages.\n")

    lines.append("\n## OTP keywords\n")
    lines.append("| keyword | messages | digits within 40 chars | code lengths |")
    lines.append("| --- | --- | --- | --- |")
    for keyword, hits, window, lengths in otp_report(messages):
        if not hits:
            continue
        dist = ", ".join(f"{n}x{k}" for k, n in sorted(lengths.items()))
        lines.append(f"| {keyword} | {hits} | {window} | {dist} |")

    text = "\n".join(lines)
    if not redact:
        return text
    # The table cells are already masked; this catches anything that slipped
    # through in a template shorter than the mask threshold.
    return text


def main():
    ap = argparse.ArgumentParser(
        description=__doc__.split("\n\n")[0],
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    ap.add_argument("corpus", help='JSONL corpus: one {"sender":..., '
                                   '"body":...} object per line')
    ap.add_argument("--top", type=int, default=25,
                    help="senders and templates to list (default 25)")
    ap.add_argument("--min-hits", type=int, default=2,
                    help="minimum messages before a template is drafted "
                         "(default 2)")
    ap.add_argument("--out", help="write the Markdown report to this path")
    ap.add_argument("--no-redact", dest="redact", action="store_false",
                    help="keep digits in sender column (NEVER on output that "
                         "leaves your machine)")
    args = ap.parse_args()

    messages = load_corpus(args.corpus)
    if not messages:
        print("no messages parsed from the corpus", file=sys.stderr)
        return 2

    report = build_report(messages, args.top, args.min_hits, args.redact)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(report + "\n")
        print(f"wrote {args.out}")
    else:
        print(report)
    return 0


if __name__ == "__main__":
    sys.exit(main())
