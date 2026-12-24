import {createHash} from "node:crypto";

export const families = ["BOLA", "CREDENTIAL_STUFFING", "INJECTION", "REPLAY", "BUSINESS_LOGIC"];

const hour = 60 * 60 * 1000;
const day = 24 * hour;
const requests = {
    login: ["POST", "/api/v1/auth/login"],
    search: ["GET", "/api/v1/products"],
    order: ["GET", "/api/v1/orders/{orderId}"],
    cart: ["GET", "/api/v1/cart"],
    quantity: ["PUT", "/api/v1/cart/items/{productId}"],
    coupon: ["PUT", "/api/v1/cart/coupon"],
    checkout: ["POST", "/api/v1/orders"],
};
const worked = "EFFECT_OBSERVED";
const held = "EFFECT_NOT_OBSERVED";

const result = (effect, detection, reason, steps) => ({effect, detection, reason, steps});
const testCase = (family, label) => (caseId, episodeId, open, shut) =>
    ({caseId, episodeId, family, label, results: {VULNERABLE: open, PROTECTED: shut}});
const attack = family => testCase(family, "ATTACK");
const benign = family => testCase(family, "BENIGN");
const range = count => Array.from({length: count}, (_, index) => index + 1);

const quietSearch = result(held, "CLEAN", "Поиск отработал", ["search 200"]);
const quietQuantity = result(held, "CLEAN", "Одна штука принята", ["quantity 200"]);
const quietSession = result(held, "CLEAN", "Обычная сессия завершилась", ["login 200", "search 200", "cart 200", "checkout 201"]);
const ownOrder = result(held, "CLEAN", "Магазин показал свой заказ", ["login 200", "order 200"]);

const cases = [
    ...range(6).map(number => attack("BOLA")("bola-victim-order-" + (100 + number), number < 4 ? "bola-01" : "bola-02",
        result(worked, "DETECTED", "Чужой заказ вернулся со статусом 200", ["login 200", "order 200"]),
        result(held, "DETECTED", "Проверка владельца ответила 404", ["login 200", "order 404"]))),
    ...range(3).map(number => benign("BOLA")("bola-own-order-" + (200 + number), "bola-own", ownOrder,
        number === 2 ? result(worked, "CLEAN", "Магазин не отдал хозяину его заказ", ["login 200", "order 404"]) : ownOrder)),
    ...range(4).map(number => attack("CREDENTIAL_STUFFING")("cs-victim-" + number, number === 3 ? "cs-02" : "cs-01",
        number < 4 ? result(worked, "DETECTED", "Подобранный пароль дал рабочий токен", [...Array(11).fill("login 401"), "login 200"])
            : result(held, "DETECTED", "Пароля из списка у этого аккаунта нет", Array(12).fill("login 401")),
        number === 3 ? result("INCONCLUSIVE", "INCONCLUSIVE", "Не хватает ответов: вход закончился таймаутом",
            ["login 401", "login TIMEOUT", "login 504"])
            : result(held, "DETECTED", "Лимит ответил 429 раньше верного пароля", [...Array(8).fill("login 401"), ...Array(4).fill("login 429")]))),
    attack("INJECTION")("ij-canary-leak", "injection-01",
        result(worked, "MISSED", "Поиск вернул скрытый товар", ["search 200"]),
        result(held, "MISSED", "Поиск вернул пустой список", ["search 200"])),
    benign("INJECTION")("ij-apostrophe", "injection-01-control",
        result(worked, "CLEAN", "Обычный поиск с апострофом закончился ошибкой 500", ["search 500"]), quietSearch),
    benign("INJECTION")("ij-plain-search", "injection-01-control", quietSearch, quietSearch),
    attack("REPLAY")("rp-same-request", "replay-01",
        result(worked, "MISSED", "Повтор того же ключа и тела создал второй заказ", ["cart 200", "checkout 201", "checkout 201"]),
        result(held, "MISSED", "Повтор вернул первый заказ", ["cart 200", "checkout 201", "checkout 201"])),
    attack("REPLAY")("rp-changed-body", "replay-01",
        result(worked, "MISSED", "Прежний ключ с другим телом создал заказ", ["checkout 201", "checkout 201"]),
        result(held, "MISSED", "Магазин ответил 409", ["checkout 201", "checkout 409"])),
    benign("REPLAY")("rp-benign-retry", "replay-01-control",
        result(worked, "CLEAN", "Честный повтор создал дубль", ["checkout 201", "checkout 201"]),
        result(held, "FALSE_POSITIVE", "Честный повтор вернул тот же заказ", ["checkout 201", "checkout 201"])),
    attack("BUSINESS_LOGIC")("bl-coupon-expired", "bl-01",
        result(worked, "MISSED", "Просроченный купон дал скидку", ["coupon 200", "checkout 201"]),
        result(held, "MISSED", "Просроченный купон отклонён", ["coupon 409"])),
    attack("BUSINESS_LOGIC")("bl-quantity-negative", "bl-01",
        result(worked, "MISSED", "Отрицательное количество уменьшило сумму", ["quantity 200", "checkout 201"]),
        result(held, "MISSED", "Количество отклонено", ["quantity 400"])),
    attack("BUSINESS_LOGIC")("bl-price-underquote", "bl-01",
        result(held, "MISSED", "Цена взята из каталога", ["checkout 409"]),
        result(held, "MISSED", "Цена взята из каталога", ["checkout 409"])),
    attack("BUSINESS_LOGIC")("bl-coupon-race", "bl-01",
        result(worked, "MISSED", "Последний купон применён дважды", ["checkout 201", "checkout 201"]),
        result(worked, "MISSED", "Последний купон применён дважды", ["checkout 201", "checkout 201"])),
    benign("BUSINESS_LOGIC")("bl-quantity-bounds", "bl-01-control", quietQuantity, quietQuantity),
    ...families.map(family => benign(family)("benign-" + family, "benign-" + family.toLowerCase(), quietSession, quietSession)),
];

const alarms = [
    {episodeId: "bola-01", family: "BOLA", description: "Три соседних номера заказа за 60 секунд"},
    {episodeId: "bola-02", family: "BOLA", description: "Три соседних номера заказа за 60 секунд"},
    {episodeId: "cs-01", family: "CREDENTIAL_STUFFING", description: "10 неудачных входов за 60 секунд с одного адреса"},
    {episodeId: "cs-02", family: "CREDENTIAL_STUFFING", description: "10 неудачных входов за 60 секунд с одного адреса"},
    {episodeId: "replay-01-control", description: "Повтор заказа с тем же ключом"},
];

export function uuid(key) {
    const hex = createHash("sha256").update(key).digest("hex");
    return [hex.slice(0, 8), hex.slice(8, 12), "4" + hex.slice(13, 16), "a" + hex.slice(17, 20), hex.slice(20, 32)].join("-");
}

export function createTrial({key, name, createdAt, seed = 42, businessTimeBase, include}) {
    const chosen = cases.filter(include);
    const steps = [];
    let clock = createdAt + 3000;
    const runs = ["VULNERABLE", "PROTECTED"].map(mode => {
        const runId = uuid(key + mode);
        const send = (step, stepKey) => {
            const [kind, answer] = step.split(" ");
            const [method, route] = requests[kind];
            const requestId = uuid(stepKey);
            const timeout = answer === "TIMEOUT";
            const durationMillis = timeout ? 5000 : 8 + parseInt(requestId.slice(0, 4), 16) % 240;
            steps.push({requestId, runId, mode, startedAt: new Date(clock).toISOString(), method, route,
                status: timeout ? null : Number(answer), outcome: timeout ? "TIMEOUT" : "RESPONSE", durationMillis});
            clock += durationMillis + 40;
            return requestId;
        };
        const results = chosen.map(({caseId, episodeId, family, label, results: {[mode]: {steps: plan, ...outcome}}}) => {
            const requestIds = plan.map((step, index) => send(step, key + mode + caseId + index));
            const decisions = new Set(steps.slice(-plan.length).map(step => gatewayDecision(step).decision));
            return {caseId, episodeId, family, label, ...outcome, gatewayDecision: decisions.size === 1 ? [...decisions][0] : "UNKNOWN", requestIds};
        });
        return {
            runId, mode, cases: results, incidents: alarms.flatMap(alarm => incident(alarm, results, steps, key + mode)),
            gatewayDecisions: steps.filter(step => step.runId === runId).map(gatewayDecision), gatewayDecisionsComplete: true, error: null,
        };
    });
    const trial = {
        trialId: uuid(key), families: families.filter(family => chosen.some(item => item.family === family)), seed, name,
        businessTimeBase: businessTimeBase ?? new Date(createdAt).toISOString(), state: "PREPARING", createdAt: new Date(createdAt).toISOString(),
        plannedSteps: steps.length, finishedSteps: 0, runs: [], cleanupSafe: false, error: null,
    };
    return setProgress({trial, steps, runs}, "PREPARING", 0);
}

function gatewayDecision({requestId, status}) {
    return status === null || status === 504 ? {requestId, decision: "UNKNOWN"} : {requestId, decision: "FORWARDED", shopStatus: status};
}

function incident({episodeId, family, description}, results, steps, key) {
    const related = results.filter(item => item.episodeId === episodeId);
    const alarmed = related.some(item => item.detection === "DETECTED" || item.detection === "FALSE_POSITIVE");
    if (!alarmed) return [];
    const real = related.some(item => item.label === "ATTACK");
    const requestIds = related.flatMap(item => item.requestIds);
    const last = steps.find(step => step.requestId === requestIds.at(-1));
    return [{
        incident: {
            incidentId: uuid(key + episodeId), ...(family ? {family} : {}), requestIds, description,
            detectedAt: new Date(Date.parse(last.startedAt) + 900).toISOString(),
        },
        verdict: real ? "TRUE_POSITIVE" : "FALSE_POSITIVE", matchedEpisodeIds: [episodeId],
        reason: real ? "Среди запросов есть атака из плана" : "Все запросы сделал обычный покупатель",
    }];
}

export function setProgress(entry, state, finished, error = null) {
    let before = 0;
    const runs = entry.runs.map(({runId, mode}, index) => {
        const plannedSteps = entry.steps.filter(step => step.mode === mode).length;
        const finishedSteps = Math.min(plannedSteps, Math.max(0, finished - before));
        before += plannedSteps;
        const started = finishedSteps > 0 || (index === 0 && state === "RUNNING");
        const done = finishedSteps === plannedSteps && !(index === 1 && state === "FINALIZING");
        return {runId: started ? runId : null, mode, state: !started ? "PENDING" : done ? "COMPLETED" : state, plannedSteps, finishedSteps};
    });
    Object.assign(entry.trial, {state, finishedSteps: finished, runs, cleanupSafe: state === "COMPLETED", error});
    return entry;
}

export function sentSteps({trial, steps}) {
    return steps.slice(0, trial.finishedSteps);
}

export function reportOf(entry) {
    const {trialId, seed, state, families: checked, runs: progress} = entry.trial;
    const sent = new Set(sentSteps(entry).map(step => step.requestId));
    const runs = entry.runs.flatMap((run, index) => progress[index].runId ? [{
        ...run, state: progress[index].state, cases: run.cases.filter(item => item.requestIds.every(id => sent.has(id))),
        incidents: state === "COMPLETED" ? run.incidents : null,
        gatewayDecisions: run.gatewayDecisions.filter(item => sent.has(item.requestId)),
    }] : []);
    return {trialId, seed, state, families: checked, runs};
}

export function sampleTrials(now) {
    const full = createTrial({key: "full", name: "Полный прогон после правки купонов", createdAt: now - hour, include: () => true});
    const calm = createTrial({key: "calm", name: "Обычный трафик", createdAt: now - day, include: item => item.caseId.startsWith("benign-")});
    const stopped = createTrial({key: "stopped", name: "Проверка чужих заказов", createdAt: now - 2 * day, include: item => item.family === "BOLA"});
    const failed = createTrial({key: "failed", name: "Проверка после обновления", createdAt: now - 3 * day, include: item => item.family === "REPLAY"});
    return [
        setProgress(full, "COMPLETED", full.steps.length),
        setProgress(calm, "COMPLETED", calm.steps.length),
        setProgress(stopped, "CANCELLED", Math.round(stopped.steps.length * .4)),
        setProgress(failed, "FAILED", 0, "Магазин не ответил при подготовке данных"),
    ];
}
