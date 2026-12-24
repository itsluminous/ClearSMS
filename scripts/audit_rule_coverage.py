#!/usr/bin/env python3
"""Audit bundled rule coverage against a real SMS corpus.

Replays the app's first two categorization stages over a corpus of messages
and reports how many are confidently categorized:

  1. Bundled rules (``app/src/main/assets/default_rules.json``), evaluated
     with the exact RuleEngine semantics: rules sorted by priority descending,
     first match wins; a rule matches when ALL present conditions hold -
     ``sender_pattern`` found in the sender, ``body_pattern`` found in the
     body (``Regex.find`` semantics, i.e. match anywhere), every
     ``body_must_contain`` term present (case-insensitive), no
     ``body_must_not_contain`` term present, and no guard named in
     ``guards_none`` matching the body. Named guards are replayed from
     ``rules/guards.json`` and ``rules/rule_guards.json`` exactly like the
     app's guard library (any-pattern match; a rule referencing an unknown
     guard id is skipped, mirroring the engine). A rule scoped by
     ``regions`` is skipped when the sender shows another country (an
     Indian ``XX-ABCDEF`` header or an international ``+``/``00`` number),
     mirroring ``SenderCountry`` (spam and scam rules are never gated).
     Only the first
     ``MAX_EVAL_BODY_LENGTH`` (1000) characters of the body are evaluated,
     mirroring ``MessageCategorizer``.
  2. Sender-ID directory (``app/src/main/assets/sender_ids.db``): the sender
     is uppercased, a two-letter TRAI route prefix (``XY-``) and a
     one-letter content-type suffix (``-S``/``-P``/``-T``/``-G``) are
     stripped, and both the stripped and raw forms are looked up.

Messages matched by neither stage are grouped by normalized sender and by
body "shape" (digits masked, whitespace collapsed) so the highest-value
missing rules are easy to spot.

The report also breaks down every ``generic-*`` rule hit by normalized
sender (ranked by count, with a redacted example each). Generic rules are
meant to be a safety net, so this breakdown is the work list for authoring
sender-specific rules that displace them. Disable it with
``--no-generic-breakdown``; tune the number of senders shown per rule with
``--generic-top``.

Input is a JSONL file (one ``{"sender": ..., "body": ...}`` object per line),
``--from-device`` (pulls the corpus from a connected Android device via
``adb shell content query --uri content://sms/inbox``), or ``--db-dump``
(reads a pulled ``mmssms.db``, useful when the provider refuses
``content query`` or when the device is rooted). Both read received messages
only: your sent messages, drafts and outbox are never loaded, because rules
only classify incoming text. ``--write-corpus`` saves
whatever was loaded as JSONL so it can be replayed without the device;
``analyze_corpus.py`` drafts rules from the same file.

PRIVACY: printed output is redacted by default - digits in printed examples
are masked as ``X`` and bodies are truncated. Nothing is written unless you
pass ``--write-corpus``, and that file is the RAW, unredacted corpus: it is
created readable by you only (mode 0600 on macOS and Linux), never overwrites
an existing file,
and is refused inside this repository. Keep it in a private scratch folder
and delete it when you are done.

Exit status is non-zero when coverage falls below ``--min-coverage`` so the
tool can gate CI or pre-release checks.

Examples:
    python3 scripts/audit_rule_coverage.py --from-device
    python3 scripts/audit_rule_coverage.py corpus.jsonl --min-coverage 70
    python3 scripts/audit_rule_coverage.py corpus.jsonl --top 40 --no-redact
"""

import argparse
import collections
import json
import os
import pathlib
import re
import shutil
import sqlite3
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
if hasattr(sys.stderr, "reconfigure"):
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")


REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_RULES = os.path.join(REPO, "app/src/main/assets/default_rules.json")
DEFAULT_SENDER_DB = os.path.join(REPO, "app/src/main/assets/sender_ids.db")
DEFAULT_GUARD_DOCS = (
    os.path.join(REPO, "rules/guards.json"),
    os.path.join(REPO, "rules/rule_guards.json"),
)

# Mirrors MessageCategorizer.MAX_EVAL_BODY_LENGTH.
MAX_EVAL_BODY_LENGTH = 1000

# Mirrors SenderIdStore's TRAI header normalization.
TRAI_PREFIX = re.compile(r"^[A-Z]{2}-")
TRAI_SUFFIX = re.compile(r"-[SPTG]$")

# Mirrors SenderCountry: the sender shapes that show a country.
DLT_HEADER = re.compile(r"^[A-Z]{2}-[A-Z0-9]{6}(?:-[SPTG])?$", re.ASCII)
PHONE_SEPARATORS = re.compile(r"[ \t()-]")
# Mirrors PhoneNumberKey: E.164 two-digit codes, and calling code -> countries
# for the regions the app's dialling table knows.
TWO_DIGIT_CODES = set(
    "20 27 30 31 32 33 34 36 39 40 41 43 44 45 46 47 48 49 "
    "51 52 53 54 55 56 57 58 60 61 62 63 64 65 66 81 82 84 86 90 91 92 93 94 95 98".split()
)
# Shared codes (1, 7, 44, 39, 61, 47, 358, 64, 972, 90) are left out: they show nothing.
CALLING_CODE_COUNTRIES = {
    "91": {"IN"}, "353": {"IE"}, "48": {"PL"}, "49": {"DE"},
    "33": {"FR"}, "34": {"ES"}, "351": {"PT"}, "31": {"NL"},
    "32": {"BE"}, "41": {"CH"}, "43": {"AT"}, "46": {"SE"},
    "45": {"DK"}, "420": {"CZ"}, "40": {"RO"}, "30": {"GR"},
    "380": {"UA"}, "971": {"AE"}, "966": {"SA"},
    "20": {"EG"}, "27": {"ZA"}, "234": {"NG"}, "254": {"KE"}, "92": {"PK"},
    "880": {"BD"}, "94": {"LK"}, "977": {"NP"}, "65": {"SG"}, "60": {"MY"},
    "62": {"ID"}, "63": {"PH"}, "66": {"TH"}, "84": {"VN"}, "81": {"JP"},
    "82": {"KR"}, "86": {"CN"}, "852": {"HK"}, "886": {"TW"},
    "55": {"BR"}, "52": {"MX"}, "54": {"AR"},
}


def sender_countries(sender):
    """Countries the sender's shape shows (mirrors SenderCountry.of)."""
    trimmed = sender.strip()
    if DLT_HEADER.match(trimmed.upper()):
        return {"IN"}
    compact = PHONE_SEPARATORS.sub("", trimmed)
    if compact.startswith("+"):
        digits = compact[1:]
    elif compact.startswith("00"):
        digits = compact[2:]
    else:
        return set()
    if len(digits) < 8 or not digits.isascii() or not digits.isdigit():
        return set()
    if digits[0] in "17":
        code = digits[0]
    elif digits[:2] in TWO_DIGIT_CODES:
        code = digits[:2]
    else:
        code = digits[:3]
    return CALLING_CODE_COUNTRIES.get(code, set())


ADB_ROW = re.compile(r"^Row: \d+ address=(.*?), body=(.*), date=(\d*)$", re.DOTALL)


# --------------------------------------------------------------------------
# Corpus loading
# --------------------------------------------------------------------------


def parse_adb_dump(text):
    """Parse ``adb shell content query`` output tolerantly.

    Rows look like ``Row: N address=..., body=..., date=...`` but bodies can
    contain embedded newlines and commas, so records are re-assembled by
    splitting on ``Row: N address=`` boundaries and anchoring on the trailing
    ``, date=<millis>`` of each record.
    """
    messages = []
    record = []
    boundary = re.compile(r"^Row: \d+ address=")
    for line in text.splitlines():
        if boundary.match(line) and record:
            messages.extend(_finish_record("\n".join(record)))
            record = []
        record.append(line)
    if record:
        messages.extend(_finish_record("\n".join(record)))
    return messages


def _finish_record(chunk):
    m = ADB_ROW.match(chunk)
    if not m:
        return []
    sender, body = m.group(1), m.group(2)
    if sender == "NULL" or body == "NULL":
        return []
    return [{"sender": sender, "body": body}]


def load_corpus_jsonl(path):
    messages = []
    with open(path, encoding="utf-8") as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
                messages.append({"sender": str(obj["sender"]), "body": str(obj["body"])})
            except (json.JSONDecodeError, KeyError, TypeError) as e:
                print(f"warning: skipping line {lineno}: {type(e).__name__}",
                      file=sys.stderr)
    return messages


def readonly_uri(path):
    """An SQLite URI that opens ``path`` read-only and never writes beside it.

    The path is percent-encoded, so a ``#``, ``?`` or ``%`` in it cannot cut
    off ``mode=ro`` and make SQLite open some other file read-write.
    ``immutable=1`` tells SQLite the file cannot change under it, so no
    ``-shm``/``-wal`` files are created next to a pulled copy.
    It also ignores any ``-wal`` file beside the copy; AOSP keeps
    ``mmssms.db`` out of WAL mode, so a single pulled file is complete.
    """
    return pathlib.Path(path).resolve().as_uri() + "?mode=ro&immutable=1"


# Telephony.Sms.MESSAGE_TYPE_INBOX: the only rows whose address is the sender.
SMS_TYPE_INBOX = 1


def load_corpus_from_db(path):
    """Read received messages (``address``/``body``) from a pulled ``mmssms.db``.

    The telephony provider stores SMS in the ``sms`` table. Only inbox rows
    are read: sent, draft, outbox, failed and queued rows hold the user's own
    text and a recipient's number, and rules never classify them. Rows without
    a body (or with a ``NULL`` address) carry nothing a rule can match, so
    they are skipped too - that is why the count here can be lower than the
    provider's.
    """
    if not os.path.isfile(path):
        print(f"error: {path} is not a file", file=sys.stderr)
        return []
    try:
        conn = sqlite3.connect(readonly_uri(path), uri=True)
    except sqlite3.Error as e:
        print(f"error: cannot open {path}: {e}", file=sys.stderr)
        return []
    # A body that is not valid UTF-8 must not abort the whole load, and the
    # decode error would quote the body itself.
    conn.text_factory = lambda b: b.decode("utf-8", "replace")
    try:
        rows = conn.execute(
            "SELECT address, body FROM sms "
            "WHERE type = ? AND body IS NOT NULL AND body != ''",
            (SMS_TYPE_INBOX,),
        ).fetchall()
    except sqlite3.Error as e:
        print(f"error: could not read the sms table in {path} "
              f"({type(e).__name__}) - is it a pulled mmssms.db?",
              file=sys.stderr)
        return []
    finally:
        conn.close()
    messages = []
    for address, body in rows:
        if address in (None, "NULL", ""):
            continue
        messages.append({"sender": str(address), "body": str(body)})
    return messages


def inside_repo(path):
    """True when ``path`` resolves into this repository checkout.

    ``os.path.realpath(os.path.abspath(...))`` rather than ``Path.resolve()``,
    which leaves a missing relative path relative on Windows before Python
    3.10 - exactly the case of a new file named from the repo root.
    """
    target = os.path.normcase(os.path.realpath(os.path.abspath(path)))
    repo = os.path.normcase(os.path.realpath(REPO))
    try:
        return os.path.commonpath([target, repo]) == repo
    except ValueError:  # different drives on Windows
        return False


def open_private_output(path, force=False):
    """Open ``path`` for writing personal data, or exit with a message.

    The file is created with mode 0600 (owner only; on Windows the folder's
    permissions apply instead). An existing file is never overwritten unless
    ``force`` is set, a symlink is never followed (Windows has no
    ``O_NOFOLLOW``, so there ``force`` can follow one), and a path inside
    this repository is refused unless ``force`` is set, so a raw corpus or
    report cannot end up one ``git add`` away from a public fork.
    """
    if inside_repo(path) and not force:
        print(f"error: {path} is inside the repository; write personal data "
              "outside it (or pass --force)", file=sys.stderr)
        sys.exit(2)
    flags = os.O_WRONLY | os.O_CREAT | getattr(os, "O_NOFOLLOW", 0)
    flags |= os.O_TRUNC if force else os.O_EXCL
    try:
        fd = os.open(path, flags, 0o600)
    except FileExistsError:
        print(f"error: {path} already exists; pick a new name (or pass "
              "--force to overwrite it)", file=sys.stderr)
        sys.exit(2)
    except OSError as e:
        print(f"error: cannot write {path}: {e.strerror}", file=sys.stderr)
        sys.exit(2)
    if force and hasattr(os, "fchmod"):
        # O_TRUNC on an existing file keeps its old mode; tighten it.
        try:
            os.fchmod(fd, 0o600)
        except OSError as e:
            print(f"warning: could not make {path} private: {e.strerror}",
                  file=sys.stderr)
    return os.fdopen(fd, "w", encoding="utf-8")


def write_corpus_jsonl(messages, path, force=False):
    with open_private_output(path, force) as f:
        for msg in messages:
            f.write(json.dumps({"sender": msg["sender"], "body": msg["body"]},
                               ensure_ascii=False) + "\n")


def find_adb(adb="adb"):
    if shutil.which(adb):
        return adb
    candidates = []
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env)
        if val:
            candidates.append(os.path.join(val, "platform-tools", "adb.exe" if sys.platform == "win32" else "adb"))
    if sys.platform == "win32":
        local_app = os.environ.get("LOCALAPPDATA")
        if local_app:
            candidates.append(os.path.join(local_app, "Android", "Sdk", "platform-tools", "adb.exe"))
    for cand in candidates:
        if os.path.isfile(cand):
            return cand
    return adb


def load_corpus_from_device(adb="adb"):
    adb = find_adb(adb)
    # The inbox only: sent messages, drafts and the outbox hold the user's own
    # text and a recipient's number, and rules never classify them.
    cmd = [adb, "shell", "content", "query", "--uri", "content://sms/inbox",
           "--projection", "address:body:date"]
    try:
        out = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                             check=True, errors="replace").stdout
    except FileNotFoundError:
        print(f"error: adb command '{adb}' not found. Make sure adb is on PATH or pass --adb <path>",
              file=sys.stderr)
        sys.exit(2)
    except subprocess.CalledProcessError as e:
        print(f"error: adb failed (exit {e.returncode}): {e.stderr.strip()}",
              file=sys.stderr)
        sys.exit(2)
    return parse_adb_dump(out)


# --------------------------------------------------------------------------
# Named guards (guard library + rule-guard extensions), as the app loads them
# --------------------------------------------------------------------------


class GuardSet:
    """Compiled named guards; ``matches`` mirrors GuardLibrary/RuleGuards.

    Java-flavoured regexes in the guard documents are compatible with
    Python's ``re`` for the shapes the ReDoS rules allow (word boundaries,
    bounded gaps, ``(?i)`` flags). Patterns that still fail to compile are
    skipped, exactly like the app's load-time degradation.
    """

    def __init__(self, doc_paths=DEFAULT_GUARD_DOCS):
        self.guards = {}
        for path in doc_paths:
            if not os.path.exists(path):
                continue
            with open(path, encoding="utf-8") as f:
                doc = json.load(f)
            for entry in doc.get("guards", []):
                patterns = []
                for pattern in entry.get("patterns", []):
                    try:
                        patterns.append(re.compile(pattern))
                    except re.error:
                        print(f"warning: guard '{entry['id']}' pattern skipped",
                              file=sys.stderr)
                self.guards.setdefault(entry["id"], []).extend(patterns)

    def is_known(self, guard_id):
        return guard_id in self.guards

    def matches(self, guard_id, body):
        # Same input cap as GuardLibrary.MAX_INPUT_LENGTH (== eval cap here).
        return any(rx.search(body) for rx in self.guards.get(guard_id, []))


# --------------------------------------------------------------------------
# Stage 1: rule engine (exact RuleEngine semantics)
# --------------------------------------------------------------------------


class RuleMatcher:
    def __init__(self, rules_path, guards=None):
        with open(rules_path, encoding="utf-8") as f:
            doc = json.load(f)
        self.rules = sorted(doc["rules"], key=lambda r: -r["priority"])
        self.guards = guards if guards is not None else GuardSet()
        self._cache = {}

    def _compiled(self, pattern):
        rx = self._cache.get(pattern)
        if rx is None:
            try:
                rx = re.compile(pattern)
            except re.error:
                rx = False  # invalid patterns are skipped, like the engine
            self._cache[pattern] = rx
        return rx or None

    def match(self, sender, body):
        """Returns the first matching rule id (priority desc), or None."""
        body = body[:MAX_EVAL_BODY_LENGTH]
        lower = body.lower()
        countries = None
        for rule in self.rules:
            m = rule.get("match", {})
            regions = m.get("regions") or []
            action = rule.get("action", {})
            scam = (action.get("category") or "").lower() == "spam" or \
                (action.get("sub_category") or "").lower() == "scam"
            if regions and not scam:
                if countries is None:
                    countries = sender_countries(sender)
                if countries and not any(r.upper() in countries for r in regions):
                    continue
            sp = m.get("sender_pattern")
            if sp is not None:
                rx = self._compiled(sp)
                if rx is None or not rx.search(sender):
                    continue
            bp = m.get("body_pattern")
            if bp is not None:
                rx = self._compiled(bp)
                if rx is None or not rx.search(body):
                    continue
            if any(t.lower() not in lower for t in m.get("body_must_contain", [])):
                continue
            if any(t.lower() in lower for t in m.get("body_must_not_contain", [])):
                continue
            guards_none = m.get("guards_none", [])
            # Unknown guard id: the rule is skipped, mirroring the engine.
            if any(not self.guards.is_known(g) for g in guards_none):
                continue
            if any(self.guards.matches(g, body) for g in guards_none):
                continue
            return rule["id"]
        return None


# --------------------------------------------------------------------------
# Stage 2: sender-ID directory
# --------------------------------------------------------------------------


class SenderDirectory:
    def __init__(self, db_path):
        self.conn = sqlite3.connect(readonly_uri(db_path), uri=True)
        self._cache = {}

    def lookup(self, sender):
        raw = sender.strip().upper()
        if raw in self._cache:
            return self._cache[raw]
        result = None
        for candidate in normalize_candidates(raw):
            row = self.conn.execute(
                "SELECT name, category FROM sender_ids WHERE sender_id = ?",
                (candidate,),
            ).fetchone()
            if row:
                result = row
                break
        self._cache[raw] = result
        return result


def normalize_candidates(raw):
    stripped = TRAI_SUFFIX.sub("", TRAI_PREFIX.sub("", raw))
    if stripped != raw and stripped:
        return [stripped, raw]
    return [raw]


# --------------------------------------------------------------------------
# Grouping and redaction
# --------------------------------------------------------------------------


def redact(text, limit=110):
    masked = re.sub(r"\d", "X", text)
    masked = re.sub(r"\s+", " ", masked).strip()
    return masked[:limit] + ("…" if len(masked) > limit else "")


PHONE_SEPARATORS_LOOSE = re.compile(r"[\s().-]")


def personal_sender(sender):
    """``<phone-number>`` or ``<email>`` when the sender is a person, else None.

    Separators are stripped first, so ``+1 (555) 123-4567`` counts as a phone
    number. Numeric business senders (long codes, aggregators) look the same
    and are treated as people too: redaction errs on the side of hiding.
    """
    raw = sender.strip()
    if "@" in raw:
        return "<email>"
    compact = PHONE_SEPARATORS_LOOSE.sub("", raw)
    digits = sum(c.isdigit() for c in compact)
    if digits >= 7 and digits >= len(compact) - 3:
        return "<phone-number>"
    return None


def normalized_sender(sender):
    personal = personal_sender(sender)
    if personal:
        return personal
    raw = sender.strip().upper()
    return normalize_candidates(raw)[0]


def body_shape(body):
    """A stable digit-masked fingerprint of the start of the body."""
    masked = re.sub(r"\d+", "N", body[:120].lower())
    masked = re.sub(r"[^a-z<>@./-]+|n(?=[^a-z])|n$", " ", masked)
    return " ".join(masked.split()[:8])


# --------------------------------------------------------------------------
# Main
# --------------------------------------------------------------------------


def main():
    ap = argparse.ArgumentParser(
        description=__doc__.split("\n\n")[0],
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    ap.add_argument("corpus", nargs="?", help="JSONL corpus file: one "
                    '{"sender":..., "body":...} object per line')
    source = ap.add_mutually_exclusive_group()
    source.add_argument("--from-device", action="store_true",
                        help="pull the corpus from a connected device via adb")
    source.add_argument("--db-dump", metavar="FILE",
                        help="read received messages from a pulled mmssms.db "
                             "instead (rooted devices, or when content query "
                             "is refused)")
    ap.add_argument("--write-corpus", metavar="FILE",
                    help="save the loaded corpus as RAW, unredacted JSONL for "
                         "offline replay (mode 0600; refuses to overwrite a "
                         "file or to write inside the repository)")
    ap.add_argument("--force", action="store_true",
                    help="let --write-corpus overwrite an existing file or "
                         "write inside the repository")
    ap.add_argument("--adb", default="adb", help="adb binary (default: adb on PATH)")
    ap.add_argument("--rules", default=DEFAULT_RULES,
                    help="path to default_rules.json")
    ap.add_argument("--sender-db", default=DEFAULT_SENDER_DB,
                    help="path to sender_ids.db")
    ap.add_argument("--top", type=int, default=40,
                    help="number of unmatched groups to print (default 40)")
    ap.add_argument("--generic-top", type=int, default=15,
                    help="senders to list per generic-* rule (default 15)")
    ap.add_argument("--no-generic-breakdown", dest="generic_breakdown",
                    action="store_false",
                    help="skip the per-sender breakdown of generic-* rule hits")
    ap.add_argument("--min-coverage", type=float, default=0.0,
                    help="exit non-zero if coverage %% falls below this")
    ap.add_argument("--no-redact", dest="redact", action="store_false",
                    help="print examples without masking digits (NEVER use on "
                         "output that leaves your machine)")
    args = ap.parse_args()
    if args.corpus and (args.from_device or args.db_dump):
        ap.error("give either a corpus file, --from-device or --db-dump, "
                 "not more than one")

    if args.from_device:
        messages = load_corpus_from_device(args.adb)
    elif args.db_dump:
        messages = load_corpus_from_db(args.db_dump)
    elif args.corpus:
        messages = load_corpus_jsonl(args.corpus)
    else:
        ap.error("provide a corpus file, --from-device or --db-dump")

    if not messages:
        print("no messages parsed from the corpus", file=sys.stderr)
        return 2

    if args.write_corpus:
        write_corpus_jsonl(messages, args.write_corpus, args.force)
        print(f"wrote {args.write_corpus} ({len(messages)} messages, raw and "
              "unredacted - keep it private and delete it when done)",
              file=sys.stderr)

    matcher = RuleMatcher(args.rules)
    directory = SenderDirectory(args.sender_db)

    rule_hits = collections.Counter()
    generic_hits = collections.defaultdict(list)
    senderid_only = 0
    unmatched = []
    for msg in messages:
        rid = matcher.match(msg["sender"], msg["body"])
        if rid:
            rule_hits[rid] += 1
            if rid.startswith("generic-"):
                generic_hits[rid].append(msg)
        elif directory.lookup(msg["sender"]):
            senderid_only += 1
        else:
            unmatched.append(msg)

    total = len(messages)
    by_rule = sum(rule_hits.values())
    covered = by_rule + senderid_only
    coverage = 100.0 * covered / total

    print(f"total messages:        {total}")
    print(f"matched by rule:       {by_rule} ({100.0 * by_rule / total:.1f}%)")
    print(f"matched by sender-ID:  {senderid_only} ({100.0 * senderid_only / total:.1f}%)")
    print(f"unmatched:             {len(unmatched)} ({100.0 * len(unmatched) / total:.1f}%)")
    print(f"coverage:              {coverage:.1f}%")

    print("\nper-rule hit counts:")
    for rid, count in rule_hits.most_common():
        print(f"  {count:6d}  {rid}")

    if args.generic_breakdown and generic_hits:
        total_generic = sum(len(v) for v in generic_hits.values())
        print(f"\ngeneric-* rule breakdown ({total_generic} hits - "
              "each sender below is a candidate for a specific rule):")
        for rid in sorted(generic_hits, key=lambda r: -len(generic_hits[r])):
            msgs = generic_hits[rid]
            senders = collections.defaultdict(list)
            for msg in msgs:
                senders[normalized_sender(msg["sender"])].append(msg)
            print(f"\n  {rid} ({len(msgs)} hits, {len(senders)} senders):")
            ranked = sorted(senders.items(), key=lambda kv: -len(kv[1]))
            for sender, hits in ranked[: args.generic_top]:
                example = hits[0]["body"]
                if args.redact:
                    example = redact(example)
                print(f"    {len(hits):6d}  {sender}\n            e.g. {example}")
            if len(ranked) > args.generic_top:
                rest = sum(len(v) for _, v in ranked[args.generic_top:])
                print(f"    {rest:6d}  … {len(ranked) - args.generic_top} more senders")

    def show(title, key_fn):
        groups = collections.defaultdict(list)
        for msg in unmatched:
            groups[key_fn(msg)].append(msg)
        ranked = sorted(groups.items(), key=lambda kv: -len(kv[1]))
        print(f"\n{title} (top {args.top}):")
        for key, msgs in ranked[: args.top]:
            example = msgs[0]["body"]
            if args.redact:
                example = redact(example)
            print(f"  {len(msgs):6d}  {key!r}\n          e.g. {example}")

    show("UNMATCHED by normalized sender", lambda m: normalized_sender(m["sender"]))
    show("UNMATCHED by body shape", lambda m: body_shape(m["body"]))

    if coverage < args.min_coverage:
        print(f"\nFAIL: coverage {coverage:.1f}% < required {args.min_coverage}%",
              file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
