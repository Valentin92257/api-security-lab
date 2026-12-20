import assert from "node:assert/strict";
import test from "node:test";
import {activeTrial, conflictMessage, isKeyConflict, resolveBase, startRequest, toLocalInput, validateStart} from "../../main/resources/static/ui/start-data.js";

const catalog = ["BOLA", "CREDENTIAL_STUFFING", "INJECTION", "REPLAY", "BUSINESS_LOGIC"];
const blank = {families: [], name: "", seed: "", businessTimeBase: "", originalBase: ""};

test("requires a known family and a whole seed within the Control range", () => {
    assert.deepEqual(Object.keys(validateStart(blank, catalog)), ["families"]);
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA", "BOLA"]}, catalog)), ["families"]);
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA", "SSRF"]}, catalog)), ["families"]);
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"]}, catalog)), []);

    for (const seed of ["12.5", "-1", "2147483648", "abc", "1e3"]) {
        assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"], seed}, catalog)), ["seed"], seed);
    }
    for (const seed of ["0", "42", "2147483647", " "]) {
        assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"], seed}, catalog)), [], seed);
    }
});

test("limits the name and rejects an unreadable data version", () => {
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"], name: "x".repeat(101)}, catalog)), ["name"]);
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"], name: "x".repeat(100)}, catalog)), []);
    assert.deepEqual(Object.keys(validateStart({...blank, families: ["BOLA"], businessTimeBase: "вчера"}, catalog)), ["businessTimeBase"]);
});

test("sends only the fields the operator filled in", () => {
    assert.deepEqual(startRequest({...blank, families: ["REPLAY", "BOLA"]}), {families: ["REPLAY", "BOLA"]});
    assert.deepEqual(startRequest({...blank, families: ["BOLA"], name: "  Проверка  ", seed: " 42 "}),
        {families: ["BOLA"], name: "Проверка", seed: 42});
});

test("keeps the original data version on repeat and converts an edited one", () => {
    const originalBase = "2026-10-23T11:59:30.500Z";
    assert.equal(resolveBase({...blank, originalBase, businessTimeBase: toLocalInput(originalBase)}), originalBase);
    assert.equal(resolveBase({...blank, originalBase, businessTimeBase: ""}), "");

    const edited = resolveBase({...blank, originalBase, businessTimeBase: "2030-01-02T03:04"});
    assert.equal(edited, new Date("2030-01-02T03:04").toISOString());
    assert.notEqual(edited, originalBase);
});

test("tells the two launch conflicts apart", () => {
    const key = "Idempotency-Key уже использован с другим запросом";
    const slot = "Слот предыдущего эксперимента ещё занят";
    assert.equal(isKeyConflict(key), true);
    assert.equal(isKeyConflict(slot), false);
    assert.equal(conflictMessage(key), "Ключ запуска использован с другими параметрами.");
    assert.equal(conflictMessage(slot), "Уже выполняется другая проверка.");
});

test("finds the trial that still holds the slot", () => {
    const done = {trialId: "a", state: "COMPLETED"};
    const running = {trialId: "b", state: "RUNNING"};
    assert.equal(activeTrial([done, running, {trialId: "c", state: "CANCELLED"}]), running);
    assert.equal(activeTrial([done, {trialId: "c", state: "FAILED"}]), null);
    assert.equal(activeTrial(undefined), null);
});
