import assert from "node:assert/strict";
import {once} from "node:events";
import {readFile} from "node:fs/promises";
import test from "node:test";
import {createMock, token} from "./mock/control.mjs";

const keys = value => Object.keys(value).sort();
const example = async name => JSON.parse(await readFile(new URL("../../../contracts/examples/" + name + ".json", import.meta.url), "utf8"));

async function open(context, options) {
    const server = createMock(options).listen(0, "127.0.0.1");
    await once(server, "listening");
    context.after(() => {
        server.closeAllConnections();
        server.close();
    });
    const origin = "http://127.0.0.1:" + server.address().port;
    return (path, {method = "GET", body, key, bearer = token} = {}) => fetch(origin + path, {
        method, body: body && JSON.stringify(body), headers: {Authorization: "Bearer " + bearer, ...(key ? {"Idempotency-Key": key} : {})},
    });
}

test("serves the shell with its assets and rejects a wrong token", async context => {
    const ask = await open(context);
    const page = await ask("/learn");
    assert.equal(page.status, 200);
    assert.match(page.headers.get("content-security-policy"), /font-src 'self'/);
    for (const [, path] of (await page.text()).matchAll(/(?:href|src)="(\/ui\/[^"]+)"/g)) assert.equal((await ask(path)).status, 200, path);
    const missing = await ask("/ui/../index.js");
    assert.equal(missing.status, 404);
    assert.match(await missing.text(), /\/ui\/app\.js/);
    const denied = await ask("/control/v1/scenarios", {bearer: "wrong"});
    assert.equal(denied.status, 401);
    assert.deepEqual(keys(await denied.json()), ["code", "requestId", "status", "title", "type"]);
});

test("answers with the same fields as the contract examples", async context => {
    const ask = await open(context);
    const {items} = await (await ask("/control/v1/trials")).json();
    assert.deepEqual(items.map(item => item.state), ["COMPLETED", "COMPLETED", "CANCELLED", "FAILED"]);
    const path = "/control/v1/trials/" + items[0].trialId;
    const [trial, steps, report] = await Promise.all(["", "/steps", "/report"].map(async part => (await ask(path + part)).json()));
    const [trialExample, stepsExample, reportExample] = await Promise.all(["trial", "steps-page", "report"].map(example));
    assert.deepEqual(keys(trial), keys(trialExample));
    assert.deepEqual(keys(trial.runs[0]), keys(trialExample.runs[0]));
    assert.deepEqual(keys(steps), keys(stepsExample));
    assert.deepEqual(keys(steps.items[0]), keys(stepsExample.items[0]));
    assert.deepEqual(keys(report), keys(reportExample));
    assert.deepEqual(keys(report.runs[0]), keys(reportExample.runs[0]));
    for (const part of ["cases", "incidents", "gatewayDecisions"]) assert.deepEqual(keys(report.runs[0][part][0]), keys(reportExample.runs[0][part][0]), part);
    for (const run of report.runs) {
        for (const group of Object.values(Object.groupBy(run.cases, item => item.episodeId))) {
            assert.equal(new Set(group.map(item => item.detection)).size, 1, group[0].episodeId);
        }
        const decisions = new Map(run.gatewayDecisions.map(item => [item.requestId, item.decision]));
        for (const item of run.cases) {
            const found = [...new Set(item.requestIds.map(id => decisions.get(id)))];
            assert.equal(item.gatewayDecision, found.length === 1 ? found[0] : "UNKNOWN", item.caseId);
        }
    }
});

test("runs a new trial to the end", async context => {
    let clock = Date.parse("2026-12-01T09:00:00Z");
    const ask = await open(context, {empty: true, now: () => clock});
    const launch = {method: "POST", body: {families: ["REPLAY"], seed: 7}, key: "6f0c3f0e-6a0e-4a51-9a53-0a3a4c1c2f10"};
    const created = await ask("/control/v1/trials", launch);
    const trial = await created.json();
    assert.deepEqual([created.status, trial.state, trial.seed, trial.runs[0].runId], [202, "PREPARING", 7, null]);
    assert.equal((await ask("/control/v1/trials", launch)).status, 200);
    assert.equal((await ask("/control/v1/trials", {...launch, body: {families: ["BOLA"]}})).status, 409);
    assert.equal((await ask("/control/v1/trials", {...launch, key: "another"})).status, 409);
    const path = "/control/v1/trials/" + trial.trialId;
    clock += 4000;
    const running = await (await ask(path)).json();
    assert.deepEqual([running.state, running.finishedSteps, running.runs[1].state], ["RUNNING", 5, "PENDING"]);
    assert.equal((await ask(path + "/report")).status, 409);
    assert.equal((await (await ask(path + "/steps")).json()).total, 5);
    clock += 60000;
    assert.equal((await (await ask(path)).json()).state, "COMPLETED");
    assert.equal((await (await ask(path + "/report")).json()).runs.length, 2);
});

test("keeps a partial report after a stop", async context => {
    let clock = Date.parse("2026-12-01T09:00:00Z");
    const ask = await open(context, {empty: true, now: () => clock});
    const {trialId} = await (await ask("/control/v1/trials", {method: "POST", body: {families: ["REPLAY"]}, key: "one"})).json();
    clock += 4000;
    const stopped = await ask("/control/v1/trials/" + trialId + "/cancel", {method: "POST"});
    assert.deepEqual([stopped.status, (await stopped.json()).state], [202, "CANCELLED"]);
    const report = await (await ask("/control/v1/trials/" + trialId + "/report")).json();
    assert.deepEqual([report.runs.length, report.runs[0].state, report.runs[0].incidents], [1, "CANCELLED", null]);
    assert.ok(report.runs[0].cases.length > 0 && report.runs[0].cases.length < 4);
});
