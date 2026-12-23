import assert from "node:assert/strict";
import test from "node:test";
import {explainStep, outcomeLabel, statusText, stepAction, stepClass, stepHeight, stepSummary} from "../../main/resources/static/ui/steps-data.js";

test("groups a step by status and outcome", () => {
    assert.equal(stepClass({status: 204, outcome: "RESPONSE"}), "ok");
    assert.equal(stepClass({status: 302, outcome: "RESPONSE"}), "redirect");
    assert.equal(stepClass({status: 404, outcome: "RESPONSE"}), "client");
    assert.equal(stepClass({status: 503, outcome: "RESPONSE"}), "server");
    assert.equal(stepClass({status: 200, outcome: "TIMEOUT"}), "timeout");
    assert.equal(stepClass({status: null, outcome: "IO_ERROR"}), "none");
});

test("describes a step with and without a status", () => {
    assert.equal(statusText({status: 403, outcome: "RESPONSE"}), "403 Ответ");
    assert.equal(statusText({status: null, outcome: "IO_ERROR"}), "Ошибка ввода-вывода");
    assert.equal(outcomeLabel("REDIRECT_REJECTED"), "Редирект отклонён");
    assert.equal(outcomeLabel(undefined), "Нет данных");
});

test("summarises the steps of a page", () => {
    assert.deepEqual(stepSummary([
        {status: 200, outcome: "RESPONSE", durationMillis: 10},
        {status: 200, outcome: "RESPONSE", durationMillis: 30},
        {status: 500, outcome: "RESPONSE", durationMillis: 90},
        {status: null, outcome: "TIMEOUT", durationMillis: 5000},
    ]), {
        total: 4,
        classes: {ok: 2, redirect: 0, client: 0, server: 1, timeout: 1, none: 0},
        averageMillis: 1283,
        maxMillis: 5000,
    });
    assert.deepEqual(stepSummary([]), {
        total: 0,
        classes: {ok: 0, redirect: 0, client: 0, server: 0, timeout: 0, none: 0},
        averageMillis: 0,
        maxMillis: 0,
    });
});

test("explains a step without promising a verdict", () => {
    assert.equal(stepAction({method: "GET", route: "/api/v1/orders/{orderId}"}), "Чтение заказа");
    assert.equal(stepAction({method: "PATCH", route: "/unknown"}), "Запрос к магазину");
    assert.match(explainStep({outcome: "TIMEOUT", status: null}), /не узнать/);
    assert.match(explainStep({outcome: "RESPONSE", status: 429}), /лимит/);
    assert.match(explainStep({outcome: "RESPONSE", status: 201}), /статус этого не показывает/);
    assert.match(explainStep({outcome: "RESPONSE", status: 503}), /не доказывает/);
});

test("keeps the bar height between a visible minimum and the full strip", () => {
    assert.equal(stepHeight({durationMillis: 0}), 22);
    assert.equal(stepHeight({durationMillis: 60000}), 100);
    assert.ok(stepHeight({durationMillis: 200}) > stepHeight({durationMillis: 20}));
});
