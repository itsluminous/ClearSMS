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
 * those senders. These checks keep the rule SHAPES that did the damage in a
 * reviewed contribution (bare-number promo rules, English-only OTP rules
 * above the scam band, a mobile-number rule filing strangers as Personal)
 * out of the build, whatever the sender:
 *
 * 1. a folder's rules declare its country in `match.regions` (folders
 *    listed in [UNTAGGED_FOLDERS] are being tagged in a follow-up);
 * 2. no regional rule files Personal (only the user's contacts grant it),
 *    or sits at the generic scam rules' priority ([SCAM_PRIORITY]) or
 *    above, where it would outrank the scam net everyone relies on. A
 *    country's own scam rules are welcome below that band;
 * 3. no regional rule matches a synthetic message from ANOTHER country in
 *    [CROSS_REGION_CORPUS], evaluated by the real engine, gate included.
 *
 * Adding a country: add its folder to [FOLDER_COUNTRIES], tag its rules, and
 * add a few of its own synthetic messages to the corpus so the next
 * country's rules are checked against it.
 */
class RegionalRulesContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun rulesRoot(): File = listOf(File("../rules"), File("rules")).first { it.isDirectory }

    /** Every rule under a non-India country folder, with that folder's name. */
    private fun regionalRules(): List<Pair<String, RuleDefinition>> {
        val root = rulesRoot()
        return root
            .walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .filter { json.parseToJsonElement(it.readText()).jsonObject.containsKey("rules") }
            .mapNotNull { file ->
                val folder = file.relativeTo(root).invariantSeparatorsPath.substringBefore('/', missingDelimiterValue = "")
                if (folder.isEmpty() || folder == "india") return@mapNotNull null
                json.decodeFromString(RuleDocument.serializer(), file.readText()).rules.map { folder to it }
            }.flatten()
            .toList()
    }

    @Test
    fun `every country folder is known`() {
        val unknown = regionalRules().map { it.first }.toSet() - FOLDER_COUNTRIES.keys
        assertThat(unknown).isEmpty()
    }

    @Test
    fun `regional rules declare their folder's country`() {
        val problems =
            regionalRules().mapNotNull { (folder, rule) ->
                val country = FOLDER_COUNTRIES[folder] ?: return@mapNotNull null
                val regions = rule.match.regions
                when {
                    regions.any { !RuleImporter.isCountryCode(it) } -> "${rule.id}: invalid code in $regions"
                    regions.isEmpty() && folder in UNTAGGED_FOLDERS -> null
                    country !in regions -> "${rule.id}: regions $regions must include $country"
                    else -> null
                }
            }
        assertThat(problems).isEmpty()
    }

    @Test
    fun `regional rules never file Personal and stay below the scam band`() {
        assertThat(regionalRules().flatMap { (_, rule) -> shapeProblems(rule) }).isEmpty()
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
    }

    /**
     * `generic-otp-06` must already catch the English wording only
     * `vn-generic-otp-01` catches today, so scoping that rule to Vietnam
     * can never cost anyone else an OTP code.
     */
    @Test
    fun `generic-otp-06 covers the English OTP wording without the Vietnamese rules`() {
        val asset = listOf(File("src/main/assets/default_rules.json"), File("app/src/main/assets/default_rules.json")).first { it.exists() }
        val withoutVietnamese =
            json
                .decodeFromString(RuleDocument.serializer(), asset.readText())
                .rules
                .filterNot { it.id in CROSS_REGION_EXEMPT }
        val result = RuleEngine().evaluate(withoutVietnamese, "AX-UNKBNK-S", "Your OTP for login: 4821. Do not share.")
        assertThat(result?.matchedRuleId).isEqualTo("generic-otp-06")
        assertThat(result?.extracted?.get("otp_code")).isEqualTo("4821")
    }

    private fun shapeProblems(rule: RuleDefinition): List<String> =
        buildList {
            val category = rule.action.category.lowercase()
            if (category == "personal") add("${rule.id}: files Personal")
            if (rule.priority >= SCAM_PRIORITY) add("${rule.id}: priority ${rule.priority} >= $SCAM_PRIORITY")
        }

    private fun crossRegionMatches(
        folder: String,
        rule: RuleDefinition,
    ): List<String> {
        if (rule.id in CROSS_REGION_EXEMPT) return emptyList()
        val home = FOLDER_COUNTRIES[folder]
        val engine = RuleEngine()
        return CROSS_REGION_CORPUS
            .filter { it.country != home }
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

        /**
         * Folders whose rules shipped before `regions` existed. Their tags
         * land in a follow-up change; until then an untagged rule there
         * runs for everyone, as it always has.
         */
        val UNTAGGED_FOLDERS = setOf("pakistan", "vietnam")

        /** The generic scam rules' priority; only those may sit this high. */
        const val SCAM_PRIORITY = 600

        /**
         * Body-only Vietnamese OTP rules that already catch English OTP
         * wording from other countries. They predate this contract. Once
         * the follow-up tags them `VN`, `generic-otp-06` carries that
         * English wording for everyone else and this list can empty.
         */
        val CROSS_REGION_EXEMPT = setOf("vn-generic-otp-01", "vn-generic-otp-02", "vn-generic-otp-03")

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
                Sample("US", "95123", "FreeMsg ShopCo: 20% off this weekend. Reply STOP to opt out."),
                Sample("US", "18005550100", "ShopCo: your order 4521 has shipped. Track at shopco.example/t/4521"),
                Sample("US", "18885550100", "Use 482913 to sign in"),
                Sample("GB", "Monzo", "You paid £12.50 to TESCO using Apple Pay."),
                Sample("GB", "Starling", "Get 5% cashback when you pay with Apple Pay this weekend! Reply STOP to opt out."),
            )
    }
}
