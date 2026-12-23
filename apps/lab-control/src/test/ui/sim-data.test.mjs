import assert from "node:assert/strict";
import test from "node:test";
import {buy, checkout, emptyCheckout, readOrder, searchCatalog, stuffing} from "../../main/resources/static/ui/sim-data.js";

test("returns a foreign order only without protection", () => {
    const own = readOrder(1, []);
    const foreign = readOrder(2, []);
    assert.equal(own.VULNERABLE.effect || own.PROTECTED.effect, false);
    assert.equal(own.PROTECTED.status, 200);
    assert.deepEqual([foreign.VULNERABLE.status, foreign.PROTECTED.status], [200, 404]);
    assert.deepEqual([foreign.VULNERABLE.effect, foreign.PROTECTED.effect], [true, false]);
});

test("raises an alarm only after three neighbouring orders", () => {
    assert.equal(readOrder(3, [2]).VULNERABLE.alarm, false);
    assert.equal(readOrder(4, [2, 3]).VULNERABLE.alarm, true);
});

test("limits password guessing after eight failures but not an early match", () => {
    const late = stuffing(200);
    assert.equal(late.VULNERABLE.totals.hit, 3);
    assert.deepEqual(late.PROTECTED.totals, {hit: 0, miss: 8, limited: 192});
    assert.equal(stuffing(60, true).PROTECTED.effect, true);
    assert.equal(stuffing(5).VULNERABLE.alarm || stuffing(5).PROTECTED.alarm, false);
});

test("tells an SQL error from a leaked product", () => {
    assert.equal(searchCatalog("lamp").VULNERABLE.effect, false);
    const broken = searchCatalog("it's");
    assert.deepEqual([broken.VULNERABLE.status, broken.VULNERABLE.effect, broken.PROTECTED.status], [500, false, 200]);
    const leaked = searchCatalog("' OR published = false --");
    assert.deepEqual([leaked.VULNERABLE.effect, leaked.PROTECTED.effect], [true, false]);
});

test("keeps one protected order on a repeated request", () => {
    let result = checkout(emptyCheckout, "K-1");
    result = checkout(result.state, "K-1");
    assert.deepEqual([result.state.open.length, result.state.shut.length], [2, 1]);
    result = checkout(result.state, "K-2");
    assert.deepEqual([result.state.shut.length, result.PROTECTED.status], [1, 409]);
});

test("checks price and quantity only in the protected shop", () => {
    const fair = buy({quantity: 1, coupon: "none", price: "fair"});
    assert.deepEqual([fair.VULNERABLE.effect, fair.PROTECTED.effect], [false, false]);
    for (const order of [{quantity: -1, coupon: "none", price: "fair"}, {quantity: 1, coupon: "none", price: "one"}]) {
        const result = buy(order);
        assert.deepEqual([result.VULNERABLE.effect, result.PROTECTED.effect], [true, false]);
    }
});
