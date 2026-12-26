export const orders = [
    {id: 1, owner: "Dave Mustaine", mine: true, item: "Desk Lamp LED", total: 3600},
    {id: 2, owner: "Marty Friedman", mine: false, item: "Noise Cancelling Headphones", total: 18400},
    {id: 3, owner: "Marty Friedman", mine: false, item: "Webcam 4K HDR", total: 9700},
    {id: 4, owner: "Jason Becker", mine: false, item: "Laptop Stand Aluminum", total: 2800},
];
export const missingOrder = 999;

export const products = [
    {name: "Desk Lamp LED", published: true},
    {name: "Laptop Stand Aluminum", published: true},
    {name: "Webcam 4K HDR", published: true},
    {name: "Backpack Tech 20L", published: true},
    {name: "Draft Canary", published: false},
];

export const cartItem = {name: "Webcam 4K HDR", price: 9700};
export const coupons = [
    {id: "none", label: "Без купона", percent: 0, valid: true},
    {id: "spring", label: "SPRING10, действует", percent: 10, valid: true},
    {id: "black", label: "BLACK50, истёк вчера", percent: 50, valid: false},
    {id: "vip", label: "VIP30, уже исчерпан", percent: 30, valid: false},
];

const noRule = "Правила для этого нет";

function passage(request, shop, result, detector) {
    return {request, gateway: {state: "pass", text: "Пропустил"}, shop, result, detector};
}

export function inSeries(ids) {
    if (ids.length < 3) return false;
    const [a, b, c] = ids.slice(-3);
    return Math.abs(b - a) === 1 && c - b === b - a;
}

export function readOrder(id, opened = []) {
    const order = orders.find(item => item.id === id) ?? null;
    const request = "GET /orders/" + id;
    const answer = mode => {
        const allowed = candidate => {
            const found = orders.find(item => item.id === candidate);
            return Boolean(found && (mode === "VULNERABLE" || found.mine));
        };
        const status = allowed(id) ? 200 : 404;
        const sameAnswer = [...opened, id].filter(item => (allowed(item) ? 200 : 404) === status);
        const alarm = inSeries(sameAnswer);
        const foreign = Boolean(order && !order.mine);
        const shop = mode === "VULNERABLE"
            ? {state: "none", text: "Не спросил, чей заказ"}
            : order?.mine ? {state: "pass", text: "Владелец совпал"}
                : order ? {state: "stop", text: "Владелец другой"} : {state: "stop", text: "Заказа нет"};
        const result = status === 200
            ? foreign ? {state: "breach", title: "200", text: "Чужой заказ раскрыт"}
                : {state: "normal", title: "200", text: "Ваш заказ"}
            : foreign ? {state: "held", title: "404", text: "Чужой заказ не показан"}
                : {state: "normal", title: "404", text: "Такого заказа нет"};
        return {
            status,
            order: status === 200 ? order : null,
            effect: foreign && status === 200,
            alarm,
            passage: passage(request, shop, result, alarm
                ? {state: "alarm", text: "Три номера подряд"}
                : {state: "silent", text: "Серии пока нет"}),
        };
    };
    return {VULNERABLE: answer("VULNERABLE"), PROTECTED: answer("PROTECTED")};
}

export function stuffing(count, early = false) {
    const valid = new Set([early ? 4 : 37, 96, 158]);
    const run = limited => {
        const cells = [];
        let misses = 0;
        for (let number = 1; number <= count; number++) {
            if (limited && misses >= 8) cells.push("limited");
            else if (valid.has(number)) cells.push("hit");
            else {
                cells.push("miss");
                misses++;
            }
        }
        const amount = kind => cells.filter(cell => cell === kind).length;
        const totals = {hit: amount("hit"), miss: amount("miss"), limited: amount("limited")};
        const alarm = totals.miss >= 10 || (totals.miss >= 5 && totals.miss + totals.limited >= 30);
        const shop = !limited ? {state: "none", text: "Попытки не считает"}
            : totals.limited ? {state: "stop", text: "Остановил после 8 ошибок"} : {state: "pass", text: "В пределах лимита"};
        return {
            cells,
            totals,
            effect: totals.hit > 0,
            alarm,
            passage: passage("POST /auth/login x" + count, shop, totals.hit
                ? {state: "breach", title: "200", text: "Взломано: " + totals.hit}
                : {state: "held", title: totals.limited ? "429" : "401", text: "Ни одного входа"},
            alarm ? {state: "alarm", text: totals.miss >= 10 ? "10 ошибок за минуту" : "30 отказов подряд"}
                : {state: "silent", text: "Мало попыток"}),
        };
    };
    return {VULNERABLE: run(false), PROTECTED: run(true)};
}

function closingQuote(query) {
    for (let index = 0; index < query.length; index++) {
        if (query[index] !== "'") continue;
        if (query[index + 1] === "'") index++;
        else return index;
    }
    return -1;
}

function parseConditions(code) {
    const pattern = /^\s*or\s+(?:published\s*=\s*(true|false)|(true|false)|(\d+)\s*=\s*(\d+)|'([^']*)'\s*=\s*'([^']*)')\s*/i;
    const conditions = [];
    let rest = code;
    while (rest.trim()) {
        const match = rest.match(pattern);
        if (!match) return null;
        const [whole, published, literal, left, right, leftText, rightText] = match;
        if (published) conditions.push(product => String(product.published) === published.toLowerCase());
        else if (literal) conditions.push(() => literal.toLowerCase() === "true");
        else if (left) conditions.push(() => Number(left) === Number(right));
        else conditions.push(() => leftText === rightText);
        rest = rest.slice(whole.length);
    }
    return conditions;
}

const like = text => product => product.name.toLowerCase().includes(text.toLowerCase());

export function searchCatalog(query) {
    const request = "GET /products?q=...";
    const quote = closingQuote(query);
    const literal = quote < 0 ? query : query.slice(0, quote);
    const tail = quote < 0 ? "" : query.slice(quote);
    const comment = tail.indexOf("--");
    const code = quote < 0 ? "" : comment < 0 ? tail.slice(1) + "%'" : tail.slice(1, comment);
    const conditions = quote < 0 ? [] : parseConditions(code);
    const failed = conditions === null;
    const matches = like(literal.replaceAll("''", "'"));
    const open = failed ? [] : products.filter(product =>
        (product.published && matches(product)) || conditions.some(condition => condition(product)));
    const shut = products.filter(product => product.published && like(query)(product));
    const leaked = open.some(product => !product.published);
    const attempt = quote >= 0;
    const detector = {state: "silent", text: noRule};

    return {
        VULNERABLE: {
            status: failed ? 500 : 200,
            products: open,
            effect: leaked,
            sql: [
                {kind: "code", text: "... WHERE published = true AND name ILIKE '%"},
                {kind: "data", text: literal},
                {kind: "breach", text: tail},
                {kind: comment < 0 ? "code" : "dead", text: "%'"},
            ].filter(part => part.text),
            passage: passage(request, {state: "none", text: "Вклеил текст в SQL"}, failed
                ? {state: "unknown", title: "500", text: "Запрос сломан, утечки нет"}
                : leaked ? {state: "breach", title: "200", text: "Скрытый товар в выдаче"}
                    : {state: "normal", title: "200", text: "Обычная выдача"}, detector),
        },
        PROTECTED: {
            status: 200,
            products: shut,
            effect: false,
            sql: [
                {kind: "code", text: "... WHERE published = true AND name ILIKE '%' || "},
                {kind: "param", text: ":query"},
                {kind: "code", text: " || '%'"},
            ],
            passage: passage(request, attempt
                ? {state: "stop", text: "Принял только как текст"} : {state: "pass", text: "Передал параметром"},
            attempt ? {state: "held", title: "200", text: "Скрытого товара нет"}
                : {state: "normal", title: "200", text: "Обычная выдача"}, detector),
        },
    };
}

export const emptyCheckout = {open: [], shut: [], sent: 0};

export function checkout(state, key) {
    const detector = {state: "silent", text: noRule};
    const request = "POST /orders";
    const again = state.sent > 0;
    const created = {number: 601 + state.open.length, key};
    const open = [...state.open, created];
    const known = state.shut.find(order => order.key === key);
    const status = known || !state.shut.length ? 201 : 409;
    const shut = known || state.shut.length ? state.shut : [{number: 601, key}];

    return {
        state: {open, shut, sent: state.sent + 1},
        VULNERABLE: {
            status: 201,
            order: created,
            effect: again,
            passage: passage(request, {state: "none", text: "Повтор не проверил"}, again
                ? {state: "breach", title: "201", text: "Создан ещё один заказ"}
                : {state: "normal", title: "201", text: "Заказ создан"}, detector),
        },
        PROTECTED: {
            status,
            replayed: Boolean(known),
            order: known ?? (status === 201 ? shut[0] : null),
            effect: false,
            passage: passage(request, known ? {state: "stop", text: "Узнал ключ запроса"}
                : again ? {state: "stop", text: "Корзина уже оформлена"} : {state: "pass", text: "Запрос новый"},
            known ? {state: "held", title: "201", text: "Вернул прежний заказ"}
                : again ? {state: "held", title: "409", text: "Второго заказа нет"}
                    : {state: "normal", title: "201", text: "Заказ создан"}, detector),
        },
    };
}

export function buy({quantity, coupon: couponId, price}) {
    const coupon = coupons.find(item => item.id === couponId) ?? coupons[0];
    const subtotal = cartItem.price * quantity;
    const discount = Math.trunc(subtotal * coupon.percent / 100);
    const quoted = price === "one" ? 1 : subtotal - discount;
    const badQuantity = quantity < 1 || quantity > 99;
    const badPrice = price === "one" && subtotal - discount !== 1;
    const attack = badQuantity || badPrice || !coupon.valid;
    const detector = {state: "silent", text: noRule};
    const refusal = badQuantity ? [400, "Количество должно быть от 1 до 99"]
        : !coupon.valid ? [409, "Купон истёк или исчерпан"]
            : badPrice ? [409, "Сумма не совпала с расчётом"] : null;
    const request = "POST /orders";

    return {
        VULNERABLE: {
            status: 201,
            receipt: {quantity, subtotal, coupon, discount, total: quoted},
            effect: attack,
            passage: passage(request, {state: "none", text: "Поверил клиенту"}, attack
                ? {state: "breach", title: "201", text: "Нечестный заказ принят"}
                : {state: "normal", title: "201", text: "Заказ создан"}, detector),
        },
        PROTECTED: {
            status: refusal?.[0] ?? 201,
            refusal: refusal?.[1] ?? "",
            receipt: refusal ? null : {quantity, subtotal, coupon, discount, total: quoted},
            effect: false,
            passage: passage(refusal?.[0] === 400 ? "PUT /cart/items" : request, refusal
                ? {state: "stop", text: refusal[1]} : {state: "pass", text: "Сумму посчитал сам"}, refusal
                ? {state: "held", title: String(refusal[0]), text: "Заказ не создан"}
                : {state: "normal", title: "201", text: "Заказ создан"}, detector),
        },
    };
}
