import {caseTransition, effectTransitions, runMetrics} from "./report-data.js";

const modes = ["VULNERABLE", "PROTECTED"];

export const issues = new Map([
    ["leak", {label: "Защита не удержала", attention: true}],
    ["harm", {label: "Пострадал обычный покупатель", attention: true}],
    ["noise", {label: "Ложная тревога", attention: true}],
    ["missed", {label: "Detector не заметил", attention: true}],
    ["unknown", {label: "Не хватает данных", attention: true}],
    ["held", {label: "Защита удержала", attention: false}],
    ["spared", {label: "Защита помогла покупателю", attention: false}],
    ["quiet", {label: "Атака не сработала нигде", attention: false}],
    ["normal", {label: "Обычный покупатель", attention: false}],
]);
const order = [...issues.keys()];

const titles = new Map([
    ["BO-01", "Чужой заказ по номеру"],
    ["bl-coupon-expired", "Просроченный купон"],
    ["bl-coupon-exhausted", "Исчерпанный купон"],
    ["bl-coupon-reselect", "Один купон дважды"],
    ["bl-coupon-valid-checkout", "Действующий купон"],
    ["bl-quantity-zero", "Количество 0"],
    ["bl-quantity-negative", "Отрицательное количество"],
    ["bl-quantity-over", "Больше 99 штук"],
    ["bl-quantity-bounds", "Минимум, 1 штука"],
    ["bl-quantity-bounds-max", "Максимум, 99 штук"],
    ["bl-price-underquote", "Заниженная цена"],
    ["bl-cart-race", "Два заказа из одной корзины разом"],
    ["bl-coupon-race", "Последний купон на двоих"],
    ["rp-same-request", "Повтор того же запроса"],
    ["rp-changed-body", "Прежний ключ, другое тело"],
    ["rp-new-key-same-revision", "Новый ключ, та же корзина"],
    ["rp-benign-retry", "Честный повтор после сбоя"],
    ["rp-new-revision", "Новая корзина"],
    ["ij-canary-leak", "Скрытый товар через поиск"],
    ["ij-apostrophe", "Апостроф в поиске"],
    ["ij-literal-percent", "Поиск со знаком процента"],
    ["ij-literal-underscore", "Поиск с подчёркиванием"],
    ["ij-plain-search", "Обычный поиск"],
]);

const patterns = [
    [/^bola-victim-order-(\d+)$/, id => "Чужой заказ № " + id],
    [/^bola-own-order-(\d+)$/, id => "Свой заказ № " + id],
    [/^bola-missing-order-(\d+)$/, id => "Несуществующий заказ № " + id],
    [/^cs-victim-(\d+)$/, id => "Вход в аккаунт жертвы № " + id],
    [/^benign-(.+)$/, () => "Обычная покупка"],
];

export function caseTitle(caseId) {
    if (titles.has(caseId)) return titles.get(caseId);
    for (const [pattern, title] of patterns) {
        const match = caseId.match(pattern);
        if (match) return title(match[1]);
    }
    return caseId;
}

export function caseIssues(pair) {
    const items = modes.map(mode => pair.get(mode)).filter(Boolean);
    const transition = caseTransition(pair);
    const found = new Set();
    if (transition === "benign") {
        const harmed = mode => pair.get(mode)?.effect === "EFFECT_OBSERVED";
        if (harmed("PROTECTED")) found.add("harm");
        else if (harmed("VULNERABLE")) found.add("spared");
        if (items.some(item => item.detection === "FALSE_POSITIVE")) found.add("noise");
        if (items.length < 2 || items.some(item => item.effect === "INCONCLUSIVE" || item.detection === "INCONCLUSIVE")) found.add("unknown");
        if (!found.size) found.add("normal");
    } else {
        if (transition === "both" || transition === "protectedOnly") found.add("leak");
        if (transition === "incomplete") found.add("unknown");
        if (transition === "vulnerableOnly") found.add("held");
        if (transition === "absent") found.add("quiet");
        if (items.some(item => item.detection === "MISSED")) found.add("missed");
        if (items.some(item => item.detection === "INCONCLUSIVE")) found.add("unknown");
    }
    return [...found].sort((a, b) => order.indexOf(a) - order.indexOf(b));
}

export function reviewQueue(pairs) {
    return pairs.map(pair => {
        const first = pair.get(modes[0]) ?? pair.get(modes[1]);
        const found = caseIssues(pair);
        return {
            pair,
            caseId: first.caseId,
            title: caseTitle(first.caseId),
            family: first.family,
            attack: caseTransition(pair) !== "benign",
            transition: caseTransition(pair),
            issues: found,
            attention: found.some(key => issues.get(key).attention),
        };
    }).sort((a, b) => order.indexOf(a.issues[0]) - order.indexOf(b.issues[0]));
}

const shopWords = {EFFECT_OBSERVED: "Выполнил запрос", EFFECT_NOT_OBSERVED: "Эффекта не допустил", INCONCLUSIVE: "Нет вывода"};
const detectorWords = {
    DETECTED: ["alarm", "Поднял тревогу"], MISSED: ["silent", "Не заметил"], FALSE_POSITIVE: ["false", "Ложная тревога"],
    CLEAN: ["quiet", "Тревоги нет"], INCONCLUSIVE: ["unknown", "Нет вывода"],
};

export function casePassage(item, mode, step) {
    if (!item) {
        const missing = {state: "unknown", text: "Нет данных"};
        return {request: "Прогон не дошёл", gateway: missing, shop: missing, result: missing, detector: missing};
    }
    const attack = item.label === "ATTACK";
    const observed = item.effect === "EFFECT_OBSERVED";
    const count = item.requestIds.length;
    const [detectorState, detectorText] = detectorWords[item.detection] ?? ["unknown", "Нет данных"];
    const result = item.effect === "INCONCLUSIVE" ? {state: "unknown", text: "Вывод сделать нельзя"}
        : attack ? observed ? {state: "breach", text: "Атака удалась"} : {state: "held", text: "Атака не удалась"}
            : observed ? {state: "breach", text: "Покупателю помешали"} : {state: "normal", text: "Всё как обычно"};
    return {
        request: step ? step.method + " " + step.route.replace(/^\/api\/v1/, "").replace(/\{\w+\}/g, "{id}") + (count > 1 ? " (всего " + count + ")" : "")
            : "Запросов: " + count,
        gateway: item.gatewayDecision === "FORWARDED" ? {state: "pass", text: "Пропустил"}
            : item.gatewayDecision === "BLOCKED" ? {state: "stop", text: "Остановил"} : {state: "unknown", text: "Нет записи"},
        shop: item.effect === "INCONCLUSIVE" ? {state: "unknown", text: shopWords.INCONCLUSIVE}
            : attack ? {state: observed ? "none" : mode === "PROTECTED" ? "stop" : "pass", text: shopWords[item.effect]}
                : {state: "pass", text: observed ? "Сработал неверно" : "Выполнил запрос"},
        result,
        detector: {state: detectorState, text: detectorText},
    };
}

export function explainCase({pair, transition, issues: found}) {
    const guarded = pair.get("PROTECTED");
    const notes = [];
    if (transition === "vulnerableOnly") notes.push("Атака сработала только без защиты. Значит, результат изменила именно защита.");
    if (transition === "both") notes.push("Атака сработала в обоих магазинах. Начните с этого кейса: проверки нет, она стоит не там или это известный остаточный риск.");
    if (transition === "protectedOnly") notes.push("Без защиты атака не сработала, а с ней сработала. Проверьте тестовые данные и порядок шагов, потом саму защиту.");
    if (transition === "absent") notes.push("Атака не сработала даже без защиты. Этот кейс не доказывает, что защита работает: сравнить не с чем.");
    if (transition === "incomplete") notes.push("Хотя бы в одном магазине вывод сделать нельзя. Такой кейс не считается ни успехом защиты, ни её провалом.");
    if (found.includes("harm")) notes.push("Обычный покупатель не смог сделать то, что имел право сделать. Защита слишком строгая или сломана.");
    if (found.includes("spared")) notes.push("Без защиты пострадал и обычный покупатель, с защитой всё сработало как надо. Уязвимость мешает не только при атаке.");
    if (found.includes("noise")) notes.push("Detector принял обычного покупателя за атакующего. Посмотрите, чем его запросы похожи на серию.");
    if (found.includes("missed")) notes.push("Хотя бы в одном магазине Detector промолчал. Либо для такой атаки нет правила, либо запросов было мало.");
    if (found.includes("normal")) notes.push("Обычная сессия прошла без помех и без тревог. Так и должно быть.");
    if (guarded?.effect === "EFFECT_NOT_OBSERVED" && guarded.gatewayDecision === "FORWARDED" && transition === "vulnerableOnly") {
        notes.push("Gateway пропустил запрос и здесь. Остановил его магазин.");
    }
    return notes;
}

const single = number => number % 10 === 1 && number % 100 !== 11;

export function conclusion(pairs, count) {
    const result = effectTransitions(pairs);
    const {vulnerableOnly, both, protectedOnly} = result.groups;
    const attacks = result.comparable + result.incomplete;
    const leaks = both.length + protectedOnly.length;
    const noisy = pairs.filter(pair => caseIssues(pair).includes("noise")).length;
    if (!pairs.length) return {title: "В отчёте нет кейсов", text: "Прогон закончился раньше, чем появились результаты."};
    if (!attacks) {
        return {
            title: noisy ? "Detector потревожил обычных покупателей" : "Обычные покупатели прошли спокойно",
            text: "В этом прогоне были только обычные сессии, атак в отчёте нет. Защиту по нему сравнить нельзя, зато видно, не мешает ли она людям.",
        };
    }
    if (!result.comparable) {
        return {title: "Сравнить магазины пока нельзя", text: "Ни у одной атаки нет вывода сразу в обоих магазинах. Причины видны в кейсах ниже."};
    }
    if (leaks) {
        return {
            title: "С защитой " + (single(leaks) ? "сработала " : "сработали ") + leaks + " из " + result.comparable + " " + count(result.comparable),
            text: vulnerableOnly.length ? "Ещё " + vulnerableOnly.length + " защита остановила. Начните с " + (single(leaks) ? "той, что прошла." : "тех, что прошли.")
                : "Защита не остановила ни одной. Начните с первого кейса в списке.",
        };
    }
    if (vulnerableOnly.length) {
        return {
            title: "Защита удержала все атаки, которые прошли без неё",
            text: "Таких " + vulnerableOnly.length + " из " + result.comparable + ". Посмотрите, что именно их остановило.",
        };
    }
    return {title: "Ни одна атака не сработала даже без защиты", text: "Оценить защиту по этому прогону нельзя: нечего было останавливать."};
}

export function detectorRows(runs) {
    const metrics = modes.map(mode => {
        const run = runs.find(item => item.mode === mode);
        return run ? runMetrics(run) : null;
    });
    return [
        ["recall", "Заметил атаки"], ["precision", "Тревога была по делу"], ["fpr", "Потревожил обычных покупателей"],
    ].map(([key, label]) => ({key, label, values: metrics.map(item => item?.[key] ?? null)}));
}

export function packDots(count, inside, {left, top, right, bottom}, largest = 7) {
    if (!count) return {radius: 0, points: []};
    for (let radius = largest; radius >= 1; radius -= .5) {
        const step = radius * 2 + Math.max(1.5, radius * .7);
        const points = [];
        for (let row = 0, y = top + radius; y <= bottom - radius; row++, y += step * .87) {
            for (let x = left + radius + (row % 2 ? step / 2 : 0); x <= right - radius; x += step) {
                if (inside(x, y, radius + 3)) points.push([x, y]);
            }
        }
        if (points.length >= count || radius === 1) {
            const centreX = points.reduce((sum, [x]) => sum + x, 0) / (points.length || 1);
            const centreY = points.reduce((sum, [, y]) => sum + y, 0) / (points.length || 1);
            const distance = ([x, y]) => Math.hypot(x - centreX, y - centreY);
            return {radius, points: points.sort((a, b) => distance(a) - distance(b)).slice(0, count)
                .sort((a, b) => a[1] - b[1] || a[0] - b[0])};
        }
    }
    return {radius: 0, points: []};
}
