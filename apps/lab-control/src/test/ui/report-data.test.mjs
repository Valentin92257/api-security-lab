import assert from "node:assert/strict";
import test from "node:test";
import {caseTransition, effectTransitions, fetchRelatedSteps, pairCases, runMetrics, verdictCounts} from "../../main/resources/static/ui/report-data.js";
import {collectJournal, exportDocument} from "../../main/resources/static/ui/export-data.js";

test("counts effect by case, detection by episode and precision by assessed incident", () => {
    const run = {
        mode: "PROTECTED",
        cases: [
            {caseId: "a", episodeId: "campaign", label: "ATTACK", effect: "EFFECT_OBSERVED", detection: "DETECTED"},
            {caseId: "b", episodeId: "campaign", label: "ATTACK", effect: "EFFECT_NOT_OBSERVED", detection: "DETECTED"},
            {caseId: "c", episodeId: "missing", label: "ATTACK", effect: "INCONCLUSIVE", detection: "INCONCLUSIVE"},
            {caseId: "d", episodeId: "shopper", label: "BENIGN", effect: "EFFECT_NOT_OBSERVED", detection: "FALSE_POSITIVE"},
        ],
        incidents: [{verdict: "TRUE_POSITIVE"}, {verdict: "FALSE_POSITIVE"}, {verdict: "UNASSESSED"}],
    };
    assert.deepEqual(runMetrics(run), {
        asr: {count: 1, total: 2}, precision: {count: 1, total: 2}, recall: {count: 1, total: 1},
        fpr: {count: 1, total: 1}, incompleteCases: 1, incompleteEpisodes: 1,
    });
    assert.equal(runMetrics({...run, incidents: null}).precision, null);
    const [pair] = pairCases([{...run, mode: "VULNERABLE"}, run]);
    assert.deepEqual([...pair.keys()], ["VULNERABLE", "PROTECTED"]);
});

test("merges related pages chronologically without sending more than 100 ids", async () => {
    const requestIds = Array.from({length: 101}, (_, index) => String(index));
    const api = {async steps(id, params) {
        assert.equal(id, "trial");
        assert.ok(params.requestIds.length <= 100);
        return {items: params.requestIds.map(requestId => ({requestId,
            startedAt: requestId === "100" ? "2026-10-23T12:00:00.00009Z" : "2026-10-23T12:00:00.0001Z",
        }))};
    }};
    const steps = await fetchRelatedSteps(api, "trial", "PROTECTED", requestIds, new AbortController().signal);
    assert.equal(steps.length, 101);
    assert.equal(steps[0].requestId, "100");
});

test("exports selected fields and retains a distinct null for unfinished incident analysis", () => {
    const payload = exportDocument(new Set(["incidents", "journal"]), {
        trial: {trialId: "a", token: "secret"},
        report: {runs: [
            {runId: "b", mode: "VULNERABLE", incidents: null},
            {runId: "c", mode: "PROTECTED", incidents: [{
                verdict: "TRUE_POSITIVE", reason: "Recorded", matchedEpisodeIds: ["episode", {jwt: "secret"}],
                incident: {incidentId: "d", description: "Recorded", headers: {Authorization: "secret"}},
            }]},
        ]},
        steps: [{requestId: "e", status: null, body: "secret"}],
    });
    assert.deepEqual(payload, {
        incidents: [
            {runId: "b", mode: "VULNERABLE", incidents: null},
            {runId: "c", mode: "PROTECTED", incidents: [{
                verdict: "TRUE_POSITIVE", matchedEpisodeIds: ["episode"], reason: "Recorded",
                incident: {incidentId: "d", description: "Recorded"},
            }]},
        ],
        journal: [{requestId: "e", status: null}],
    });
});

test("downloads the whole journal as of the first page", async () => {
    const pages = [];
    const api = {async steps(id, {limit, offset}) {
        pages.push(offset);
        assert.equal(limit, 100);
        return {total: offset === 0 ? 105 : 108, items: Array.from({length: offset === 0 ? 100 : 8},
            (_, index) => offset + index)};
    }};
    const seen = [];
    const items = await collectJournal(api, "trial", new AbortController().signal, (done, total) => seen.push([done, total]));
    assert.deepEqual(pages, [0, 100]);
    assert.deepEqual(seen, [[100, 105], [105, 105]]);
    assert.equal(items.at(-1), 104);
});

test("compares paired security cases without treating missing results as protection", () => {
    const item = (caseId, effect, extra = {}) => ({caseId, family: "BOLA", label: "ATTACK", effect, ...extra});
    const seen = "EFFECT_OBSERVED";
    const absent = "EFFECT_NOT_OBSERVED";
    const pairs = pairCases([
        {mode: "VULNERABLE", cases: [item("limited", seen), item("both", seen), item("reversed", absent),
            item("neither", absent), item("missing", seen), item("unknown", seen), item("ordinary", absent, {label: "BENIGN"})]},
        {mode: "PROTECTED", cases: [item("limited", absent, {gatewayDecision: "FORWARDED", detection: "DETECTED"}),
            item("both", seen), item("reversed", seen), item("neither", absent, {gatewayDecision: "UNKNOWN"}),
            item("unknown", "INCONCLUSIVE"), item("ordinary", absent, {label: "BENIGN"})]},
    ]);
    assert.deepEqual(effectTransitions(pairs), {
        groups: {vulnerableOnly: ["limited"], both: ["both"], protectedOnly: ["reversed"], absent: ["neither"]},
        comparable: 4, incomplete: 2, passedWithoutEffect: 1, detectedWithoutEffect: 1,
    });
});

test("does not compare cases with conflicting family or traffic labels", () => {
    const candidate = {caseId: "a", family: "BOLA", label: "ATTACK", effect: "EFFECT_OBSERVED"};
    for (const change of [{family: "REPLAY"}, {label: "BENIGN"}]) {
        const result = effectTransitions(pairCases([
            {mode: "VULNERABLE", cases: [candidate]},
            {mode: "PROTECTED", cases: [{...candidate, ...change}]},
        ]));
        assert.equal(result.comparable, 0);
        assert.equal(result.incomplete, 1);
    }
});

test("classifies a case pair by where the effect was observed", () => {
    const item = (effect, extra = {}) => ({caseId: "a", family: "BOLA", label: "ATTACK", effect, ...extra});
    const pair = (before, after) => new Map([["VULNERABLE", item(before)], ["PROTECTED", item(after)]]);
    assert.equal(caseTransition(pair("EFFECT_OBSERVED", "EFFECT_NOT_OBSERVED")), "vulnerableOnly");
    assert.equal(caseTransition(pair("EFFECT_OBSERVED", "EFFECT_OBSERVED")), "both");
    assert.equal(caseTransition(pair("EFFECT_NOT_OBSERVED", "EFFECT_OBSERVED")), "protectedOnly");
    assert.equal(caseTransition(pair("EFFECT_NOT_OBSERVED", "EFFECT_NOT_OBSERVED")), "absent");
    assert.equal(caseTransition(pair("INCONCLUSIVE", "EFFECT_NOT_OBSERVED")), "incomplete");
    assert.equal(caseTransition(new Map([["VULNERABLE", item("EFFECT_NOT_OBSERVED", {label: "BENIGN"})]])), "benign");
    assert.equal(caseTransition(new Map([["PROTECTED", item("EFFECT_OBSERVED")]])), "incomplete");
});

test("counts incident verdicts and ignores unknown ones", () => {
    assert.deepEqual(verdictCounts([{verdict: "TRUE_POSITIVE"}, {verdict: "TRUE_POSITIVE"}, {verdict: "UNASSESSED"},
        {verdict: "OTHER"}, {}]), {TRUE_POSITIVE: 2, FALSE_POSITIVE: 0, UNASSESSED: 1});
});
