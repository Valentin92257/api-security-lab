import assert from "node:assert/strict";
import test from "node:test";
import {pairCases} from "../../main/resources/static/ui/report-data.js";
import {caseIssues, casePassage, caseTitle, conclusion, detectorRows, explainCase, packDots, reviewQueue}
    from "../../main/resources/static/ui/review-data.js";

const item = (caseId, label, effect, detection, extra = {}) => ({
    caseId, episodeId: caseId, family: "BOLA", label, effect, detection, gatewayDecision: "FORWARDED", reason: "", requestIds: ["1"], ...extra,
});
const observed = "EFFECT_OBSERVED";
const absent = "EFFECT_NOT_OBSERVED";
const pairsOf = (...cases) => pairCases([
    {mode: "VULNERABLE", cases: cases.map(([id, label, first]) => item(id, label, ...first))},
    {mode: "PROTECTED", cases: cases.filter(([, , , second]) => second).map(([id, label, , second]) => item(id, label, ...second))},
]);
const word = () => "атак";

test("puts a failed protection first and a calm case last", () => {
    const queue = reviewQueue(pairsOf(
        ["calm", "BENIGN", [absent, "CLEAN"], [absent, "CLEAN"]],
        ["held", "ATTACK", [observed, "DETECTED"], [absent, "DETECTED"]],
        ["missed", "ATTACK", [observed, "MISSED"], [absent, "MISSED"]],
        ["harm", "BENIGN", [absent, "CLEAN"], [observed, "CLEAN"]],
        ["leak", "ATTACK", [observed, "DETECTED"], [observed, "DETECTED"]],
    ));
    assert.deepEqual(queue.map(entry => entry.caseId), ["leak", "harm", "missed", "held", "calm"]);
    assert.deepEqual(queue.filter(entry => entry.attention).map(entry => entry.caseId), ["leak", "harm", "missed"]);
});

test("does not blame the protection for harm seen only without it", () => {
    const [pair] = pairsOf(["rp-benign-retry", "BENIGN", [observed, "CLEAN"], [absent, "CLEAN"]]);
    assert.deepEqual(caseIssues(pair), ["spared"]);
});

test("marks a case without a pair as unknown", () => {
    const [pair] = pairsOf(["one", "ATTACK", [observed, "DETECTED"], null]);
    assert.deepEqual(caseIssues(pair), ["unknown"]);
    assert.equal(casePassage(pair.get("PROTECTED"), "PROTECTED").result.state, "unknown");
    const [calm] = pairsOf(["two", "BENIGN", [absent, "CLEAN"], null]);
    assert.deepEqual(caseIssues(calm), ["unknown"]);
});

test("does not claim that the shop let an attack through when there is no effect", () => {
    const passage = casePassage(item("a", "ATTACK", absent, "MISSED"), "PROTECTED", {method: "GET", route: "/api/v1/orders/{orderId}"});
    assert.deepEqual([passage.request, passage.gateway.state, passage.result.state], ["GET /orders/{id}", "pass", "held"]);
    assert.equal(casePassage(item("a", "ATTACK", "INCONCLUSIVE", "INCONCLUSIVE"), "PROTECTED").shop.state, "unknown");
});

test("names known cases and keeps an unknown id", () => {
    assert.equal(caseTitle("bola-victim-order-18"), "Чужой заказ № 18");
    assert.equal(caseTitle("bl-coupon-race"), "Последний купон на двоих");
    assert.equal(caseTitle("benign-BOLA"), "Обычная покупка");
    assert.equal(caseTitle("something-new"), "something-new");
});

test("draws a conclusion for every kind of report", () => {
    const attack = (id, first, second) => [id, "ATTACK", [first, "DETECTED"], [second, "DETECTED"]];
    const calm = ["calm", "BENIGN", [absent, "CLEAN"], [absent, "CLEAN"]];
    assert.equal(conclusion([], word).title, "В отчёте нет кейсов");
    assert.equal(conclusion(pairsOf(calm), word).title, "Обычные покупатели прошли спокойно");
    assert.equal(conclusion(pairsOf(attack("a", observed, absent), calm), word).title, "Защита удержала все атаки, которые прошли без неё");
    assert.equal(conclusion(pairsOf(attack("a", observed, observed), attack("b", observed, absent)), word).title, "С защитой сработала 1 из 2 атак");
    assert.equal(conclusion(pairsOf(attack("a", absent, absent)), word).title, "Ни одна атака не сработала даже без защиты");
    assert.equal(conclusion(pairsOf(attack("a", "INCONCLUSIVE", absent)), word).title, "Сравнить магазины пока нельзя");
});

test("explains every case and keeps missing metrics empty", () => {
    const queue = reviewQueue(pairsOf(
        ["a", "ATTACK", [observed, "DETECTED"], [observed, "MISSED"]], ["b", "BENIGN", [absent, "CLEAN"], [absent, "FALSE_POSITIVE"]]));
    for (const entry of queue) assert.ok(explainCase(entry).length);
    const rows = detectorRows([{mode: "VULNERABLE", cases: [], incidents: null}]);
    assert.ok(rows.every(row => row.values.every(value => value === null)));
});

test("fits every dot inside its region", () => {
    const inside = (x, y, margin) => Math.hypot(x - 50, y - 50) <= 50 - margin;
    const box = {left: 0, top: 0, right: 100, bottom: 100};
    for (const count of [0, 1, 13, 120]) {
        const {points, radius} = packDots(count, inside, box);
        assert.equal(points.length, count);
        assert.ok(points.every(([x, y]) => inside(x, y, radius)));
    }
});
