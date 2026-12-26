import assert from "node:assert/strict";
import test from "node:test";
import {createControlClient} from "../static/ui/control.js";

function answer(context, ...args) {
    context.mock.method(globalThis, "fetch", async () => new Response(...args));
}

test("reports a lost connection when the proxy cannot reach Control", async context => {
    answer(context, "<html>502 Bad Gateway</html>", {status: 502});
    await assert.rejects(createControlClient().scenarios(), {status: 0, message: "Нет связи с Control"});
});

test("keeps the problem returned by Control", async context => {
    answer(context, JSON.stringify({title: "База недоступна", requestId: "id-1"}), {status: 503});
    await assert.rejects(createControlClient().scenarios(), {status: 503, message: "База недоступна", requestId: "id-1"});
});
