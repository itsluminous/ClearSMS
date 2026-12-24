package app.clearsms.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import java.io.File

/**
 * The merge-time contract for rule sets written for one country
 * (`rules/<country>/`, every folder except `india`, whose generic and scam
 * rules are everyone's safety net).
 *
 * The runtime region gate ([SenderCountry]) only sees a country when the
 * sender's shape shows one. Many senders show none (`HDFCBK`, `MCB`,
 * `TPBank`), so a country's rules still meet other countries' messages from
 * those senders. These checks catch the rules that did the damage in a
 * reviewed contribution (bare-number promo rules, English-only OTP rules
 * above the scam band, a mobile-number rule filing strangers as Personal)
 * before they ship:
 *
 * 1. rule documents live in a known country folder (or `india`), and a
 *    folder's rules declare exactly its country in `match.regions`. The
 *    rules in [UNTAGGED_RULE_IDS] predate the field and are tagged in a
 *    follow-up; a rule added there now must be tagged;
 * 2. no regional rule files Personal (only the user's contacts grant it)
 *    or Spam, flags a scam, or sits above [MAX_REGIONAL_PRIORITY], the top
 *    of the institution band. Spam and scam rules are never gated at
 *    runtime (a scammer chooses the sender), so a country folder is no
 *    place for them: one would run for everyone. They go through the
 *    generic scam rules' review instead;
 * 3. no regional rule that is not bound to its own senders uses a bare
 *    number as a pattern alternative or a `body_must_contain` term
 *    (`618|...`, `\b12306\b`): a number is in every country's amounts,
 *    references and codes;
 * 4. no regional rule matches a synthetic message from ANOTHER country in
 *    [CROSS_REGION_CORPUS], evaluated by the real engine, gate included.
 *    This only catches what the corpus happens to contain, so checks 2 and
 *    3 carry the general shapes.
 *
 * Every bundled rule must use valid country codes, and India's rules -
 * the `generic-*` and scam rules among them - carry none, so they keep
 * running for everyone. No test can tell a rule's country from its text,
 * so keeping another country's rules out of `india/` is a review decision;
 * the test only refuses a known country folder nested there.
 *
 * Adding a country: add its folder to [FOLDER_COUNTRIES], tag its rules, and
 * add a few of its own synthetic messages to the corpus so the next
 * country's rules are checked against it.
 */
class RegionalRulesContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun rulesRoot(): File = listOf(File("../rules"), File("rules")).first { it.isDirectory }

    /** Every rules document under `rules/`, with the first path segment (empty for a file directly under it). */
    private fun ruleDocuments(): List<Pair<String, RuleDocument>> {
        val root = rulesRoot()
        return root
            .walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .filter { json.parseToJsonElement(it.readText()).jsonObject.containsKey("rules") }
            .map { file ->
                val path = file.relativeTo(root).invariantSeparatorsPath
                val folder = if ('/' in path) path.substringBefore('/') else ""
                folder to json.decodeFromString(RuleDocument.serializer(), file.readText())
            }.toList()
    }

    /** Every rule under a non-India country folder, with that folder's name. */
    private fun regionalRules(): List<Pair<String, RuleDefinition>> =
        ruleDocuments()
            .filter { (folder, _) -> folder.isNotEmpty() && folder != INDIA_FOLDER }
            .flatMap { (folder, doc) -> doc.rules.map { folder to it } }

    @Test
    fun `rule documents live in a known country folder`() {
        val folders = ruleDocuments().map { it.first }.toSet()
        assertThat(folders - FOLDER_COUNTRIES.keys - INDIA_FOLDER).isEmpty()
    }

    @Test
    fun `every bundled rule uses valid country codes`() {
        val bad =
            ruleDocuments()
                .flatMap { it.second.rules }
                .filter { rule -> rule.match.regions.any { !RuleImporter.isCountryCode(it) } }
                .map { "${it.id}: ${it.match.regions}" }
        assertThat(bad).isEmpty()
    }

    @Test
    fun `India's rules carry no country scope and hold no other country's folder`() {
        val root = rulesRoot()
        val india = File(root, INDIA_FOLDER)
        val hidden =
            india
                .walkTopDown()
                .filter { it.isDirectory && it != india }
                .map { it.name }
                .filter { it in FOLDER_COUNTRIES.keys }
                .toList()
        assertThat(hidden).isEmpty()
        val scoped =
            ruleDocuments()
                .filter { it.first == INDIA_FOLDER }
                .flatMap { it.second.rules }
                .filter { it.match.regions.isNotEmpty() }
                .map { "${it.id}: ${it.match.regions}" }
        assertThat(scoped).isEmpty()
    }

    @Test
    fun `regional rules declare exactly their folder's country`() {
        val problems =
            regionalRules().mapNotNull { (folder, rule) ->
                val country = FOLDER_COUNTRIES.getValue(folder)
                val regions = rule.match.regions
                when {
                    regions.isEmpty() && rule.id in UNTAGGED_RULE_IDS -> null
                    regions != listOf(country) -> "${rule.id}: regions $regions must be [$country]"
                    else -> null
                }
            }
        assertThat(problems).isEmpty()
    }

    @Test
    fun `the untagged list only shrinks`() {
        val byId = regionalRules().associate { it.second.id to it.second }
        assertThat(UNTAGGED_RULE_IDS - byId.keys).isEmpty()
        // A tagged rule must leave the list, so the waiver can never cover a tag removed later.
        assertThat(
            UNTAGGED_RULE_IDS.filter {
                byId
                    .getValue(it)
                    .match.regions
                    .isNotEmpty()
            },
        ).isEmpty()
    }

    @Test
    fun `regional rules never file Personal or Spam and stay inside the institution band`() {
        assertThat(regionalRules().flatMap { (_, rule) -> shapeProblems(rule) }).isEmpty()
    }

    /**
     * Country scam wording is proposed for the generic scam rules, which run
     * for everyone at the top of the priority order. Hold every spam and
     * scam rule, in any folder, to the bare-number check.
     */
    @Test
    fun `no spam or scam rule anywhere keys on a bare number`() {
        val problems =
            ruleDocuments()
                .flatMap { it.second.rules }
                .filter { it.action.category.equals("spam", true) || it.action.subCategory.equals("scam", true) }
                .flatMap { bareNumberProblems(it) }
        assertThat(problems).isEmpty()
    }

    @Test
    fun `regional rules do not match another country's messages`() {
        assertThat(regionalRules().flatMap { (folder, rule) -> crossRegionMatches(folder, rule) }).isEmpty()
    }

    /**
     * The checks are only worth having if they fail on the shapes that did
     * the damage. A synthetic rule set like the reviewed one must trip every
     * check. (Fixture rules only - nothing here is a shipped rule.)
     */
    @Test
    fun `the checks reject the shapes of the reviewed China contribution`() {
        val fixture =
            listOf(
                RuleDefinition(
                    id = "fixture-promo-618",
                    priority = 320,
                    match = RuleMatch(bodyPattern = "(?:618|双十一)", regions = listOf("CN")),
                    action = RuleAction(category = "promotional", subCategory = "offer"),
                ),
                RuleDefinition(
                    id = "fixture-travel-12306",
                    priority = 390,
                    match = RuleMatch(bodyPattern = "12306", regions = listOf("CN")),
                    action = RuleAction(category = "important", subCategory = "travel"),
                ),
                RuleDefinition(
                    id = "fixture-otp-en",
                    priority = 646,
                    match = RuleMatch(bodyPattern = "(?i)verification\\s+code\\s+is\\s+(\\d{4,8})", regions = listOf("CN")),
                    action = RuleAction(category = "otp", extract = mapOf("otp_code" to "$1")),
                ),
                RuleDefinition(
                    id = "fixture-personal-mobile",
                    priority = 150,
                    match = RuleMatch(senderPattern = "^(?:\\+?86)?1[3-9]\\d{9}$", regions = listOf("CN")),
                    action = RuleAction(category = "personal"),
                ),
            )
        val caught = fixture.filter { shapeProblems(it).isNotEmpty() || crossRegionMatches("china", it).isNotEmpty() }
        assertThat(caught.map { it.id }).containsExactlyElementsIn(fixture.map { it.id })
        // Each shape check must hold on its own, not only through the corpus.
        assertThat(fixture.filter { shapeProblems(it).isNotEmpty() }.map { it.id }).containsExactlyElementsIn(fixture.map { it.id })
        val boundaryAnchored =
            RuleDefinition(
                id = "fixture-hotline",
                priority = 300,
                match = RuleMatch(bodyPattern = "(?<!\\d)95588(?!\\d)|\\b95533\\b", regions = listOf("CN")),
                action = RuleAction(category = "important", subCategory = "bank_alert"),
            )
        val mustContain =
            boundaryAnchored.copy(
                id = "fixture-must",
                match = RuleMatch(bodyMustContain = listOf("618"), regions = listOf("CN")),
            )
        val broadSender =
            boundaryAnchored.copy(
                id = "fixture-broad",
                match = RuleMatch(senderPattern = "\\d", bodyPattern = "12306", regions = listOf("CN")),
            )
        val spam = boundaryAnchored.copy(id = "fixture-spam", match = RuleMatch(bodyPattern = "安全账户"), action = RuleAction("spam"))
        val scamFlag =
            boundaryAnchored.copy(
                id = "fixture-scam",
                match = RuleMatch(bodyPattern = "安全账户"),
                action = RuleAction("important", "scam"),
            )
        val tricky =
            listOf("618\\s", "\\D618\\D", "[6]18", "618+", "618(?:\\.\\d+)?").mapIndexed { i, p ->
                boundaryAnchored.copy(id = "fixture-tricky-$i", match = RuleMatch(bodyPattern = p))
            }
        val spaced = boundaryAnchored.copy(id = "fixture-spaced", match = RuleMatch(bodyMustContain = listOf(" 618 ")))
        val anySender =
            listOf("^.+$", "^\\d+$", ".*|^8079$", "[^0-9]+$").mapIndexed { i, p ->
                boundaryAnchored.copy(id = "fixture-sender-$i", match = RuleMatch(senderPattern = p, bodyPattern = "618"))
            }
        for (rule in listOf(boundaryAnchored, mustContain, broadSender, spam, scamFlag, spaced) + tricky + anySender) {
            assertThat(shapeProblems(rule)).isNotEmpty()
        }
    }

    private fun shapeProblems(rule: RuleDefinition): List<String> =
        buildList {
            val category = rule.action.category
            if (category.equals("personal", ignoreCase = true)) add("${rule.id}: files Personal")
            if (category.equals("spam", ignoreCase = true)) add("${rule.id}: files Spam")
            if (rule.action.subCategory.equals("scam", ignoreCase = true)) add("${rule.id}: flags a scam")
            if (rule.priority > MAX_REGIONAL_PRIORITY) add("${rule.id}: priority ${rule.priority} > $MAX_REGIONAL_PRIORITY")
            if (!isSenderBound(rule.match.senderPattern)) addAll(bareNumberProblems(rule))
        }

    /**
     * Pattern alternatives and `body_must_contain` terms that hold a digit
     * but no letter once escapes, character classes, quantifiers and group
     * syntax are removed: `618`, `\\b12306\\b`, `618\\s`, `[6]18`, ` 618 `.
     * A number is in every country's amounts, references and codes.
     */
    private fun bareNumberProblems(rule: RuleDefinition): List<String> {
        val pieces =
            rule.match.bodyPattern
                ?.split('|')
                .orEmpty() + rule.match.bodyMustContain
        val bare =
            pieces.filter { piece ->
                val digitsLeft = piece.replace(LOOKAROUND, "").replace(CLASS_OR_QUANTIFIER, "")
                digitsLeft.any { it in '0'..'9' } && digitsLeft.none(Char::isLetter)
            }
        return if (bare.isEmpty()) emptyList() else listOf("${rule.id}: bare number alternative(s) $bare without a sender of its own")
    }

    /**
     * Whether a sender pattern ties the rule to particular senders, judged by
     * behaviour rather than by shape: it must match none of [UNRELATED_SENDERS],
     * other countries' and other brands' sender ids. `^.+$`, `\\d` or
     * `^95\\d{3}$` match some of them and bind nothing.
     */
    private fun isSenderBound(pattern: String?): Boolean {
        if (pattern == null) return false
        val regex = runCatching { Regex(pattern) }.getOrNull() ?: return false
        return UNRELATED_SENDERS.none { regex.containsMatchIn(it) }
    }

    private fun crossRegionMatches(
        folder: String,
        rule: RuleDefinition,
    ): List<String> {
        val home = FOLDER_COUNTRIES[folder]
        val engine = RuleEngine()
        val waived = CROSS_REGION_EXEMPT[rule.id].orEmpty()
        return CROSS_REGION_CORPUS
            .filter { it.country != home }
            .filter { it.body !in waived }
            .filter { engine.evaluate(listOf(rule), it.sender, it.body) != null }
            .map { "${rule.id} matches ${it.country} sample '${it.sender}: ${it.body.take(50)}'" }
    }

    private data class Sample(
        val country: String,
        val sender: String,
        val body: String,
    )

    private companion object {
        /** `rules/<folder>/` -> ISO 3166-1 alpha-2 code its rules are for. */
        val FOLDER_COUNTRIES = mapOf("pakistan" to "PK", "vietnam" to "VN", "china" to "CN")

        const val INDIA_FOLDER = "india"

        /**
         * Rules that shipped before `regions` existed. Their tags land in a
         * follow-up change; until then each runs for everyone, as it always
         * has. The list may only shrink: a new rule must be tagged.
         */
        val UNTAGGED_RULE_IDS =
            setOf(
                "hbl-otp-01",
                "hbl-service-notice-01",
                "meezan-card-purchase-01",
                "meezan-bill-payment-01",
                "meezan-transfer-out-01",
                "meezan-transfer-in-01",
                "meezan-atm-withdrawal-01",
                "meezan-profit-credit-01",
                "meezan-credit-01",
                "meezan-reversal-01",
                "meezan-cash-deposit-01",
                "meezan-ecommerce-otp-01",
                "meezan-service-notice-01",
                "jazzcash-loan-offer-01",
                "bidv-debit-01",
                "bidv-credit-01",
                "bidv-otp-01",
                "bidv-otp-02",
                "tpbank-debit-01",
                "tpbank-credit-01",
                "tpbank-creditcard-debit-01",
                "tpbank-statement-bill-01",
                "tpbank-otp-01",
                "tpbank-alert-01",
                "vn-generic-otp-01",
                "vn-generic-otp-02",
                "vn-generic-otp-03",
                "vn-gov-public-service-01",
                "vn-gov-public-advisory-01",
                "vn-generali-insurance-due-01",
                "vn-generali-insurance-notice-01",
                "vn-service-account-notice-01",
                "vinaphone-data-balance-01",
                "vinaphone-promo-offer-01",
                "vinaphone-service-notice-01",
                "vn-flight-schedule-change-01",
                "vn-travel-account-notice-01",
            )

        /**
         * Top of the institution band (docs/adding-rules.md: institution
         * rules 100-500, scam checks about 600). Higher outranks every other
         * country's bank rules, and from 600 the generic scam rules too.
         */
        const val MAX_REGIONAL_PRIORITY = 500

        /** Lookarounds, stripped first: `(?<!\\d)618(?!\\d)` is a bare number too. */
        val LOOKAROUND = Regex("""\(\?<?[=!][^)]*\)""")

        /** Escapes (`\\b`, `\\s`, `\\d`), character classes, `{m,n}` quantifiers and inline flags: no letters of their own. */
        val CLASS_OR_QUANTIFIER = Regex("""\\.|\[[^\]]*\]|\{[\d,]*\}|\(\?[a-zA-Z]*[):]""")

        /**
         * Sender ids no country rule may claim: other countries' banks and
         * carriers, brands, short codes and numbers of every common shape.
         */
        val UNRELATED_SENDERS =
            listOf(
                "HDFCBK",
                "UNKBNK",
                "ICICIB",
                "AX-UNKBNK-S",
                "MCB",
                "UBL",
                "Vietcombank",
                "MBBank",
                "Monzo",
                "95123",
                "56767",
                "1069000000",
                "18005550100",
                "+919800000000",
                "9800000001",
                "+8613800000000",
            )

        /**
         * Rule id -> the corpus samples it is allowed to match. Only
         * `vn-generic-otp-01`, a body-only Vietnamese OTP rule whose English
         * branch already catches other countries' wording ("Your OTP for
         * login: 4821"), and only for that sample. It predates this contract. The follow-up that tags them `VN` must
         * first give that English wording a generic rule of its own, so no
         * other country's OTP loses its code; then this list empties.
         */
        val CROSS_REGION_EXEMPT: Map<String, Set<String>> =
            mapOf("vn-generic-otp-01" to setOf("Your OTP for login: 4821. Do not share."))

        /**
         * Synthetic messages, each labelled with the country it comes from.
         * Bare senders on purpose: those show the gate nothing, so these
         * are the messages only this contract protects. All values invented.
         */
        val CROSS_REGION_CORPUS =
            listOf(
                Sample(
                    "IN",
                    "HDFCBK",
                    "Rs.618.00 debited from HDFC Bank A/c **1234 on 03-12-26 to VPA shop@okaxis (UPI Ref No 512345678901).",
                ),
                Sample("IN", "UNKBNK", "Rs.618.00 Dr. from A/c XX7788 on 11-11-26 to UPI demo@okbank. Avl Bal Rs 1,000.00"),
                Sample("IN", "SBIUPI", "Dear UPI user A/C X1234 debited by 618.0 on date 03Dec26 trf to SHOP Refno 512345678901. -SBI"),
                Sample("IN", "UNKBNK", "INR 12,306.00 is Cr. to your account no. XX7788 by NEFT. Bal INR 312306.00"),
                Sample("IN", "SBIINB", "Your A/c XX1234 credited with Rs.500.00 by NEFT UTR 409559812345 on 03-12-26. -SBI"),
                Sample(
                    "IN",
                    "ICICIT",
                    "INR 2,499.00 spent using ICICI Bank Card XX1234 on 03-Dec-26 on Apple Pay. Avl Limit: INR 50,000.00.",
                ),
                Sample("IN", "ICICIB", "412306 is your OTP to login. Do not share."),
                Sample("IN", "ANSHBL", "Your OTP is 955981. Do not share it."),
                Sample("IN", "UNKBNK", "Your OTP for login: 4821. Do not share."),
                Sample("IN", "HDFCBK", "482913 is your OTP to add your card ending 1234 to Apple Pay"),
                Sample(
                    "IN",
                    "RANDOM",
                    "Your verification code is 482913. Your bank account is blocked due to KYC, click http://bit.ly/kyc to verify",
                ),
                Sample("IN", "XCOURR", "Your shipment 4061877 is out for delivery today"),
                Sample("IN", "XXBANK", "Txn of Rs 618.00 on card XX1234 at ABC STORE was declined due to insufficient balance"),
                Sample("IN", "+919800000000", "Flat 618, come by 7"),
                Sample("IN", "9800000001", "Meet at 6:18 near gate 12306?"),
                Sample("PK", "MCB", "Rs.618 debited from your MCB A/c *1234 via IBFT on 03-Dec-26."),
                Sample("PK", "UBL", "Your OTP for UBL Digital is 482913. Do not share it with anyone."),
                Sample("PK", "3001234567", "Kal 6:18 par milte hain"),
                Sample("VN", "Vietcombank", "SD TK 0123456789 -618,000VND luc 03-12-2026 10:11:12. SD 1,000,000VND. Ref MBVCB.123456"),
                Sample("VN", "MBBank", "TK 0123456789 +12,306,000VND luc 03/12/26. SD: 20,000,000VND"),
                Sample("CN", "95588", "您尾号1234卡12月03日支出(消费)128.00元，余额1,000.00元。"),
                Sample("CN", "1069000000", "【某商城】双十一大促，满300减50，拒收请回复R"),
                Sample("CN", "+8613800000000", "验证码482913，5分钟内有效，请勿泄露。"),
                Sample("US", "95123", "FreeMsg ShopCo: 20% off this weekend. Reply STOP to opt out."),
                Sample("US", "18005550100", "ShopCo: your order 4521 has shipped. Track at shopco.example/t/4521"),
                Sample("US", "18885550100", "Use 482913 to sign in"),
                Sample("GB", "Monzo", "You paid £12.50 to TESCO using Apple Pay."),
                Sample("GB", "Starling", "Get 5% cashback when you pay with Apple Pay this weekend! Reply STOP to opt out."),
            )
    }
}
