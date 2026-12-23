import {randomUUID} from "node:crypto";
import {readFile} from "node:fs/promises";
import {createServer} from "node:http";
import {createTrial, families, reportOf, sampleTrials, sentSteps, setProgress} from "./data.mjs";

export const token = "demo";

const assets = new URL("../../../main/resources/static/", import.meta.url);
const assetTypes = {css: "text/css", js: "text/javascript", woff2: "font/woff2", png: "image/png"};
const assetPath = /^\/ui\/(?:[a-z-]+\.(css|js|woff2)|lab-mark\.(png))$/;
const uuidPart = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
const pagePath = new RegExp("^/(?:|index\\.html|learn|new|trials/" + uuidPart + "(?:/report|/incidents(?:/" + uuidPart + ")?)?)$");
const trialPath = /^\/trials\/([^/]+)(?:\/(cancel|report|steps))?$/;
const contentSecurityPolicy = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; connect-src 'self'; "
    + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
const problemCodes = {400: "INVALID_REQUEST", 401: "UNAUTHORIZED", 404: "NOT_FOUND", 409: "CONFLICT", 500: "INTERNAL_ERROR"};
const preparing = 3;
const finalizing = 3;
const stepsPerSecond = 5;

class Problem extends Error {
    constructor(status, title) {
        super(title);
        this.status = status;
    }
}

export function createMock({empty = false, now = Date.now} = {}) {
    const trials = empty ? [] : sampleTrials(now());
    const launches = new Map();
    let active = null;

    return createServer(async (request, response) => {
        const url = new URL(request.url, "http://localhost");
        try {
            if (url.pathname.startsWith("/control/v1/")) {
                const [status, body] = await control(request, url);
                send(response, status, "application/json", JSON.stringify(body));
            } else {
                await shell(url.pathname, response);
            }
        } catch (error) {
            const status = error.status ?? 500;
            const body = {type: "urn:lab:problem:http-error", title: error.message, status, code: problemCodes[status], requestId: randomUUID()};
            send(response, status, "application/problem+json", JSON.stringify(body));
        }
    });

    async function control(request, {pathname, searchParams}) {
        if (request.headers.authorization !== "Bearer " + token) throw new Problem(401, "Требуется Operator Bearer");
        advance();
        const path = pathname.slice("/control/v1".length);
        const route = request.method + " " + path.replace(trialPath, (_, id, action) => "/trials/{id}" + (action ? "/" + action : ""));
        if (route === "GET /scenarios") return [200, families];
        if (route === "GET /trials") return [200, pageOf(trials.map(entry => entry.trial), searchParams)];
        if (route === "POST /trials") return start(request);
        const entry = trials.find(item => item.trial.trialId === path.match(trialPath)?.[1]);
        if (!entry) throw new Problem(404, "Эксперимент не найден");
        if (route === "GET /trials/{id}") return [200, entry.trial];
        if (route === "GET /trials/{id}/steps") return [200, pageOf(filterSteps(entry, searchParams), searchParams)];
        if (route === "GET /trials/{id}/report") {
            if (entry === active?.entry) throw new Problem(409, "Отчёт ещё не сформирован");
            return [200, reportOf(entry)];
        }
        if (route === "POST /trials/{id}/cancel") {
            if (entry === active?.entry) {
                setProgress(entry, "CANCELLED", entry.trial.finishedSteps);
                active = null;
            }
            return [202, entry.trial];
        }
        throw new Problem(404, "Эксперимент не найден");
    }

    async function start(request) {
        const text = await new Response(request).text();
        const key = request.headers["idempotency-key"];
        const previous = launches.get(key);
        if (previous) {
            if (previous.text !== text) throw new Problem(409, "Idempotency-Key уже использован с другим запросом");
            return [200, previous.entry.trial];
        }
        const body = parse(text);
        if (!key || !body?.families?.length || !body.families.every(family => families.includes(family))) {
            throw new Problem(400, "Некорректные параметры запроса");
        }
        if (active) throw new Problem(409, "Слот предыдущего эксперимента ещё занят");
        const createdAt = now();
        const entry = createTrial({
            key, createdAt, name: body.name ?? "Проверка " + new Date(createdAt).toLocaleString("ru-RU"),
            seed: body.seed ?? Math.floor(Math.random() * 2 ** 31), businessTimeBase: body.businessTimeBase,
            include: item => body.families.includes(item.family),
        });
        launches.set(key, {text, entry});
        trials.unshift(entry);
        active = {entry, createdAt};
        return [202, entry.trial];
    }

    function advance() {
        if (!active) return;
        const {entry, createdAt} = active;
        const running = (now() - createdAt) / 1000 - preparing;
        const total = entry.steps.length;
        const finished = Math.min(total, Math.max(0, Math.floor(running * stepsPerSecond)));
        const state = running < 0 ? "PREPARING" : finished < total ? "RUNNING"
            : running < total / stepsPerSecond + finalizing ? "FINALIZING" : "COMPLETED";
        setProgress(entry, state, finished);
        if (state === "COMPLETED") active = null;
    }
}

function filterSteps(entry, query) {
    const mode = query.get("mode");
    const ids = query.getAll("requestId");
    return sentSteps(entry).filter(step => (!mode || step.mode === mode) && (!ids.length || ids.includes(step.requestId)));
}

function pageOf(items, query) {
    const limit = Number(query.get("limit") ?? 20);
    const offset = Number(query.get("offset") ?? 0);
    return {items: items.slice(offset, offset + limit), total: items.length};
}

function parse(text) {
    try {
        return JSON.parse(text);
    } catch {
        return null;
    }
}

async function shell(path, response) {
    const [, extension, image] = path.match(assetPath) ?? [];
    if (extension || image) {
        const file = await readFile(new URL("." + path, assets)).catch(() => {
            throw new Problem(404, "Файл не найден");
        });
        send(response, 200, assetTypes[extension ?? image], file);
        return;
    }
    if (!pagePath.test(path)) throw new Problem(401, "Требуется Operator Bearer");
    send(response, 200, "text/html; charset=utf-8", await readFile(new URL("index.html", assets)),
        {"Content-Security-Policy": contentSecurityPolicy, "Referrer-Policy": "no-referrer"});
}

function send(response, status, type, body, headers = {}) {
    response.writeHead(status, {"Content-Type": type, "Cache-Control": "no-store", ...headers});
    response.end(body);
}
