#!/usr/bin/env python3
"""Draft rules from a real SMS corpus.

``audit_rule_coverage.py`` answers "which messages fall through". This script
answers the next question - "what should I write to catch them". It reads the
same JSONL corpus (``{"sender": ..., "body": ...}`` per line), replays the
bundled rules over it exactly like the audit does, and prints:

  1. Senders, ranked, with the shape of each sender id and how many of its
     messages no specific rule catches.
  2. Digit-masked templates of recurring messages that no specific rule
     catches (unmatched, or caught only by a ``generic-*`` safety-net rule),
     so one template is one row instead of one row per transaction.
  3. A candidate ``body_pattern`` per template that repeats at least
     ``--min-hits`` times, with the number of messages it really matches:
     its own template, and everything else in the corpus.
  4. OTP keyword counts and code lengths, per keyword.

Everything is a draft. A candidate pattern is a literal template with digit
runs widened to the lengths seen, so it says nothing about near-misses. Read
the "other matches" column, then check the pattern by hand before copying it
into a rule (see ``docs/adding-rules.md`` sections 5 and 6).

Privacy: output is redacted by default. Senders that are phone numbers or
email addresses are shown as ``<phone-number>`` / ``<email>`` and never get
templates, because those are people rather than services, and every digit in
a template is masked. Numeric business senders look like phone numbers and are
skipped too. Names, email
addresses and URLs inside a business message are NOT masked: read the report
before pasting it anywhere. ``--no-redact`` shows raw senders, drafts from
personal numbers too and adds one raw example per template; never use it on
output that leaves your machine. ``--out`` is created readable by you only
(mode 0600 on macOS and Linux), never overwrites an existing file and is
refused inside this repository.

Usage (keep every file in a private scratch folder outside the repository):

    python3 scripts/analyze_corpus.py ~/sms-scratch/corpus.jsonl
    python3 scripts/analyze_corpus.py ~/sms-scratch/corpus.jsonl \\
        --out ~/sms-scratch/corpus_report.md

Build the corpus first, either from the device or from a pulled database::

    python3 scripts/audit_rule_coverage.py --from-device \\
        --write-corpus ~/sms-scratch/corpus.jsonl
    python3 scripts/audit_rule_coverage.py --db-dump ~/sms-scratch/mmssms.db \\
        --write-corpus ~/sms-scratch/corpus.jsonl
"""

import argparse
import collections
import json
import os
import re
import sys

# The audit script holds the corpus loader, the rule replay and the redaction
# helpers; reuse them so both tools agree. ``python3 -I`` does not put this
# folder on sys.path, so add it explicitly.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import audit_rule_coverage as audit  # noqa: E402

DIGIT_RUN = re.compile(r"\d+")
# A number as it appears in a message: digit groups joined by "," or ".", so
# "82,500.00" and "1,29,730.55" are one token and share a template.
NUMBER = re.compile(r"\d+(?:[.,]\d+)*")
WHITESPACE = re.compile(r"\s+")
# Stands in for a number inside a template. A NUL never occurs in SMS text,
# so a literal "{d}" in a message cannot be mistaken for it.
DIGIT_TOKEN = "\x00"
PHONE_SEPARATORS = re.compile(r"[\s().-]")

# Lengths a one-time code realistically has; shorter or longer runs near an
# OTP keyword are times, amounts or phone numbers.
OTP_CODE_LENGTHS = range(4, 9)

OTP_KEYWORDS = (
    "otp", "one time password", "one-time password", "verification code",
    "one-time code", "security code",
    "验证码", "校验码", "动态码", "动态密码", "交易码", "验证密码", "短信密码",
    "确认码", "授权码",
)

# Sender id shapes, checked in order. Only used to label the sender table.
DLT_HEADER = re.compile(r"^[A-Z]{2}-[A-Z0-9]{6}(?:-[SPTG])?$", re.ASCII)
SHORT_CODE = re.compile(r"^\d{3,6}$", re.ASCII)
ALPHANUMERIC_ID = re.compile(r"^[A-Za-z0-9 ._&-]{2,11}$", re.ASCII)

# Mirrors RuleImporter.MAX_PATTERN_LENGTH.
MAX_PATTERN_LENGTH = 512


def personal_sender(sender):
    """``<phone-number>`` or ``<email>`` when the sender is a person, else None.

    Separators are stripped first, so ``+1 (555) 123-4567`` counts as a phone
    number. Numeric business senders (long codes, aggregators) look the same
    and are treated as people too: redaction errs on the side of hiding.
    """
    raw = sender.strip()
    if "@" in raw:
        return "<email>"
    compact = PHONE_SEPARATORS.sub("", raw)
    digits = sum(c.isdigit() for c in compact)
    if digits >= 7 and digits >= len(compact) - 3:
        return "<phone-number>"
    return None


def shown_sender(sender, redact):
    if not redact:
        return sender.strip()
    return personal_sender(sender) or audit.normalized_sender(sender)


def sender_kind(sender):
    personal = personal_sender(sender)
    if personal:
        return "email address" if personal == "<email>" else "phone number"
    raw = sender.strip()
    if DLT_HEADER.match(raw.upper()):
        return "DLT header (India)"
    if SHORT_CODE.match(raw):
        return "short code"
    if ALPHANUMERIC_ID.match(raw):
        return "alphanumeric id"
    return "other"


def template(body):
    """Collapse a message to a template: every number masked, whitespace squeezed.

    Only the first ``MAX_EVAL_BODY_LENGTH`` characters are kept, because the
    app never evaluates a pattern beyond them.
    """
    text = body[: audit.MAX_EVAL_BODY_LENGTH]
    text = NUMBER.sub(DIGIT_TOKEN, text)
    return WHITESPACE.sub(" ", text).strip()


def number_spans(bodies):
    """Per masked position: (min length, max length, saw a separator).

    Bodies that share a template have the same numbers of tokens, in the same
    order, so positions line up.
    """
    spans = None
    for body in bodies:
        tokens = NUMBER.findall(body[: audit.MAX_EVAL_BODY_LENGTH])
        if spans is None:
            spans = [[len(t), len(t), not t.isdigit()] for t in tokens]
            continue
        for span, t in zip(spans, tokens):
            span[0] = min(span[0], len(t))
            span[1] = max(span[1], len(t))
            span[2] = span[2] or not t.isdigit()
    return spans or []


def number_regex(lo, hi, separated):
    if separated:
        # Starts with a digit, then digits and separators, bounded both ways.
        return r"\d[\d,.]{%d,%d}" % (lo - 1, hi - 1)
    return r"\d{%d}" % lo if lo == hi else r"\d{%d,%d}" % (lo, hi)


def candidate_pattern(tmpl, spans):
    """Turn a template into a bounded regex.

    Literal text is escaped, each masked number becomes a bounded digit class for
    the lengths seen at that position (``\\d{4,6}``, or ``\\d[\\d,.]{3,9}`` for
    amounts with separators), and every space becomes ``\\s+`` so line breaks
    and double spaces still match. Nothing is unbounded except the
    whitespace runs, which sit between literal text and cannot backtrack
    against each other.
    """
    parts = []
    chunks = tmpl.split(DIGIT_TOKEN)
    for i, chunk in enumerate(chunks):
        words = chunk.split(" ")
        parts.append(r"\s+".join(re.escape(w) for w in words))
        if i < len(chunks) - 1:
            lo, hi, separated = spans[i] if i < len(spans) else (1, 12, True)
            parts.append(number_regex(lo, hi, separated))
    return "".join(parts)


def classify(messages, matcher):
    """The matching rule id (or None) for every message."""
    return [(msg, matcher.match(msg["sender"], msg["body"])) for msg in messages]


def needs_rule(rid):
    """A message is worth a rule when no rule, or only a generic one, caught it."""
    return rid is None or rid.startswith("generic-")


def otp_report(messages):
    rows = []
    for keyword in OTP_KEYWORDS:
        needle = keyword.lower()
        hits = 0
        lengths = collections.Counter()
        for msg in messages:
            low = msg["body"].lower()
            start = low.find(needle)
            if start == -1:
                continue
            hits += 1
            while start != -1:
                tail = msg["body"][start + len(needle): start + len(needle) + 40]
                for run in DIGIT_RUN.findall(tail):
                    if len(run) in OTP_CODE_LENGTHS:
                        lengths[len(run)] += 1
                start = low.find(needle, start + 1)
        rows.append((keyword, hits, lengths))
    return rows


def md_cell(text):
    """Make display text safe inside a Markdown table cell.

    Only for senders and examples, never for a pattern: a pattern is printed
    in a fenced block, byte for byte, so what you copy is what was tested.
    """
    return text.replace("|", "\\|").replace("`", "'").replace("\n", " ")


def fenced(text):
    """A fenced code block that holds ``text`` exactly, backticks included."""
    longest = max((len(run) for run in re.findall(r"`+", text)), default=0)
    fence = "`" * max(3, longest + 1)
    return f"{fence}\n{text}\n{fence}"


def build_report(messages, matcher, top, min_hits, redact):
    lines = []
    classified = classify(messages, matcher)
    total = len(messages)

    lines.append("# SMS corpus report\n")
    lines.append("> Generated from your own messages. Digits are masked, but names, "
                 "email addresses and URLs are not: read every line before you "
                 "share any of it.\n")
    if not redact:
        lines.append("> **UNREDACTED (--no-redact): raw senders and message text. "
                     "Do not share this file.**\n")

    senders = collections.Counter()
    open_by_sender = collections.Counter()
    kinds = {}
    for msg, rid in classified:
        key = shown_sender(msg["sender"], redact)
        senders[key] += 1
        kinds.setdefault(key, sender_kind(msg["sender"]))
        if needs_rule(rid):
            open_by_sender[key] += 1
    lines.append(f"{total} messages, {len(senders)} senders.\n")

    lines.append("\n## Senders\n")
    lines.append("Ranked by message count. `no specific rule` counts messages that "
                 "no rule caught, or that only a `generic-*` safety-net rule caught.\n")
    lines.append("| messages | no specific rule | sender | kind |")
    lines.append("| ---: | ---: | --- | --- |")
    for sender, count in senders.most_common(top):
        lines.append(f"| {count} | {open_by_sender[sender]} | {md_cell(sender)} "
                     f"| {kinds[sender]} |")
    if len(senders) > top:
        lines.append(f"\n_({len(senders) - top} more senders not shown.)_\n")

    groups = collections.defaultdict(list)
    for msg, rid in classified:
        if not needs_rule(rid):
            continue
        if redact and personal_sender(msg["sender"]):
            continue
        groups[(shown_sender(msg["sender"], redact), template(msg["body"]))].append(msg["body"])

    lines.append("\n## Recurring templates without a specific rule\n")
    lines.append("One entry per sender and digit-masked template, most frequent first. "
                 "`own` is how many of the template's messages the pattern matches, "
                 "`other` how many other messages in the corpus it would also match. "
                 "Each pattern is a JSON string in a code block, ready to paste as "
                 "`body_pattern`."
                 + ("" if not redact else
                    " Phone-number and email senders are left out, and so are "
                    "numeric business senders, which look the same.") + "\n")
    ranked = sorted(groups.items(), key=lambda kv: -len(kv[1]))
    drafted = 0
    for (sender, tmpl), bodies in ranked:
        if drafted >= top:
            break
        if len(bodies) < min_hits or len(tmpl) < 12:
            continue
        drafted += 1
        lines.append(f"\n### {drafted}. {md_cell(sender)}: {len(bodies)} messages\n")
        pattern = candidate_pattern(tmpl, number_spans(bodies))
        if len(pattern) > MAX_PATTERN_LENGTH:
            lines.append(f"_The drafted pattern is longer than {MAX_PATTERN_LENGTH} "
                         "characters. Anchor a rule on a shorter distinctive phrase "
                         "instead._")
            continue
        rx = re.compile(pattern)
        own = sum(1 for b in bodies if rx.search(b[: audit.MAX_EVAL_BODY_LENGTH]))
        other = sum(1 for m in messages
                    if rx.search(m["body"][: audit.MAX_EVAL_BODY_LENGTH])) - own
        lines.append(f"own {own}, other {other}\n")
        lines.append(fenced(json.dumps(pattern, ensure_ascii=False)))
        if not redact:
            lines.append("\nExample (raw):\n")
            lines.append(fenced(bodies[0]))
    lines.append(f"\n{drafted} templates with at least {min_hits} messages.\n")

    lines.append("\n## OTP keywords\n")
    lines.append(f"Code lengths count digit runs of {OTP_CODE_LENGTHS.start} to "
                 f"{OTP_CODE_LENGTHS.stop - 1} characters within 40 characters "
                 "after the keyword.\n")
    lines.append("| keyword | messages | code lengths |")
    lines.append("| --- | ---: | --- |")
    for keyword, hits, lengths in otp_report(messages):
        if not hits:
            continue
        dist = ", ".join(f"{n}x{k}" for k, n in sorted(lengths.items())) or "-"
        lines.append(f"| {keyword} | {hits} | {dist} |")

    return "\n".join(lines)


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
    ap.add_argument("--rules", default=audit.DEFAULT_RULES,
                    help="path to default_rules.json")
    ap.add_argument("--out", help="write the Markdown report to this path "
                                  "(mode 0600; refuses to overwrite a file or "
                                  "to write inside the repository)")
    ap.add_argument("--force", action="store_true",
                    help="let --out overwrite an existing file or write inside "
                         "the repository")
    ap.add_argument("--no-redact", dest="redact", action="store_false",
                    help="show raw senders, draft from personal numbers and add "
                         "a raw example per template (NEVER on output that "
                         "leaves your machine)")
    args = ap.parse_args()

    try:
        messages = audit.load_corpus_jsonl(args.corpus)
    except OSError as e:
        print(f"error: cannot read {args.corpus}: {e.strerror}", file=sys.stderr)
        return 2
    if not messages:
        print("no messages parsed from the corpus", file=sys.stderr)
        return 2

    matcher = audit.RuleMatcher(args.rules)
    report = build_report(messages, matcher, args.top, args.min_hits, args.redact)
    if args.out:
        with audit.open_private_output(args.out, args.force) as f:
            f.write(report + "\n")
        print(f"wrote {args.out}", file=sys.stderr)
    else:
        print(report)
    return 0


if __name__ == "__main__":
    sys.exit(main())
