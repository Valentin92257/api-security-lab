const outcomes = new Map([
    ["RESPONSE", "Ответ"],
    ["CONTRACT_VIOLATION", "Нарушение контракта"],
    ["REDIRECT_REJECTED", "Редирект отклонён"],
    ["TIMEOUT", "Таймаут"],
    ["IO_ERROR", "Ошибка ввода-вывода"],
    ["INTERRUPTED", "Прерван"],
]);

export const stepClasses = [
    ["ok", "Выполнен (2xx)"],
    ["redirect", "Редирект (3xx)"],
    ["client", "Отказ (4xx)"],
    ["server", "Ошибка сервера (5xx)"],
    ["timeout", "Таймаут"],
    ["none", "Без ответа"],
];

const routes = [
    [/^POST .*\/auth\/login$/, "Вход по логину и паролю"],
    [/^POST .*\/auth\/register$/, "Регистрация"],
    [/^GET .*\/orders\/[^/]+$/, "Чтение заказа"],
    [/^GET .*\/users\/[^/]+$/, "Чтение профиля"],
    [/^GET .*\/products$/, "Поиск по каталогу"],
    [/^GET .*\/cart$/, "Просмотр корзины"],
    [/^PUT .*\/cart\/items\/[^/]+$/, "Изменение количества"],
    [/^PUT .*\/cart\/coupon$/, "Выбор купона"],
    [/^POST .*\/orders$/, "Оформление заказа"],
];

const statuses = new Map([
    [400, "Магазин не принял данные запроса."],
    [401, "Вход не удался или токен не подошёл."],
    [403, "Доступ запрещён."],
    [404, "Объекта нет, или магазин не признался, что он чужой."],
    [409, "Запрос противоречит текущему состоянию, например корзина уже оформлена."],
    [429, "Слишком много попыток, сработал лимит."],
    [502, "Gateway не смог связаться с магазином."],
    [504, "Gateway не дождался магазина."],
]);

const failures = new Map([
    ["TIMEOUT", "Ответ не пришёл вовремя. Выполнил ли магазин операцию, по этому шагу не узнать."],
    ["IO_ERROR", "Связь оборвалась. Шаг не доказывает ни атаку, ни защиту."],
    ["INTERRUPTED", "Шаг остановлен отменой или лимитом времени прогона."],
    ["CONTRACT_VIOLATION", "Ответ не совпал с описанием API, поэтому его содержимому нельзя доверять."],
    ["REDIRECT_REJECTED", "Магазин попытался перенаправить запрос, генератор за редиректами не ходит."],
]);

export function outcomeLabel(value) {
    return outcomes.get(value) ?? value ?? "Нет данных";
}

export function stepClass(step) {
    if (step.outcome === "TIMEOUT") return "timeout";
    if (step.status == null) return "none";
    if (step.status < 300) return "ok";
    if (step.status < 400) return "redirect";
    if (step.status < 500) return "client";
    return "server";
}

export function statusText(step) {
    return (step.status == null ? "" : step.status + " ") + outcomeLabel(step.outcome);
}

export function stepSummary(steps) {
    const classes = {ok: 0, redirect: 0, client: 0, server: 0, timeout: 0, none: 0};
    let total = 0;
    let sum = 0;
    let max = 0;
    for (const step of steps) {
        classes[stepClass(step)]++;
        total++;
        sum += step.durationMillis;
        max = Math.max(max, step.durationMillis);
    }
    return {total, classes, averageMillis: total ? Math.round(sum / total) : 0, maxMillis: max};
}

export function stepAction(step) {
    const line = step.method + " " + step.route;
    return routes.find(([pattern]) => pattern.test(line))?.[1] ?? "Запрос к магазину";
}

export function explainStep(step) {
    if (failures.has(step.outcome)) return failures.get(step.outcome);
    if (step.status == null) return "Ответа нет, вывод по этому шагу сделать нельзя.";
    if (statuses.has(step.status)) return statuses.get(step.status);
    if (step.status < 300) return "Магазин выполнил запрос. Был ли это вред, видно только по данным, статус этого не показывает.";
    if (step.status < 400) return "Магазин ответил перенаправлением.";
    if (step.status < 500) return "Магазин отказал.";
    return "Ошибка на стороне сервера. Она не доказывает ни успех атаки, ни защиту.";
}

export function stepHeight(step) {
    const share = Math.log10(Math.max(1, step.durationMillis)) / Math.log10(5000);
    return Math.round(22 + 78 * Math.min(1, share));
}
