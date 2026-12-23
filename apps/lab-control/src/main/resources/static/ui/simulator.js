import {button, el, iconButton, modeClass, modes, plural} from "./dom.js";
import {icon} from "./icons.js";
import {buy, cartItem, checkout, coupons, emptyCheckout, missingOrder, orders, readOrder, searchCatalog, stuffing} from "./sim-data.js";
import {trackBoard} from "./track.js";

const rubles = new Intl.NumberFormat("ru-RU");
const money = value => rubles.format(value).replaceAll("\u2212", "-") + " руб.";
const builders = {
    BOLA: ordersBench, CREDENTIAL_STUFFING: stuffingBench, INJECTION: searchBench, REPLAY: replayBench, BUSINESS_LOGIC: cartBench,
};

export function simulator(family, task, achieve = () => {}) {
    const board = trackBoard();
    const scenes = new Map(modes.map(mode => [mode, el("div", {class: "scene " + modeClass[mode]})]));
    const verdict = el("p", {class: "bench-verdict", role: "status"});

    const stage = {
        achieve,
        idle(passages, draw) {
            board.show(passages);
            for (const [mode, scene] of scenes) scene.replaceChildren(...draw(mode));
        },
        async send(results, draw, summary, achieved = []) {
            for (const scene of scenes.values()) scene.classList.add("waiting");
            verdict.textContent = "";
            const finished = await board.play({VULNERABLE: results.VULNERABLE.passage, PROTECTED: results.PROTECTED.passage});
            if (!finished) return;
            for (const [mode, scene] of scenes) {
                scene.classList.remove("waiting");
                scene.replaceChildren(...draw(mode, results[mode]));
            }
            verdict.textContent = summary;
            for (const id of achieved) achieve(id);
        },
    };
    const controls = builders[family](stage);
    return el("div", {class: "bench"},
        el("div", {class: "bench-controls"}, el("p", {class: "bench-task"}, task), controls),
        board.element, verdict, el("div", {class: "scenes"}, ...scenes.values()));
}

const waiting = request => {
    const passage = {
        request, gateway: {state: "idle", text: ""}, shop: {state: "idle", text: ""},
        result: {state: "idle", text: ""}, detector: {state: "idle", text: ""},
    };
    return {VULNERABLE: passage, PROTECTED: passage};
};

function ordersBench(stage) {
    let opened = [];
    const cards = [...orders, {id: missingOrder}].map(order => {
        const card = el("button", {type: "button", class: "order-pick", "aria-pressed": "false"},
            el("strong", {class: "numbers"}, "№ " + order.id),
            el("span", null, order.mine ? "ваш" : order.owner ? "чужой" : "не существует"));
        card.addEventListener("click", () => {
            for (const other of cards) other.setAttribute("aria-pressed", String(other === card));
            open(order);
        });
        return card;
    });
    stage.idle(waiting("GET /orders/..."), () => [hint("Здесь появится ответ магазина")]);
    return el("div", {class: "order-picks", role: "group", "aria-label": "Номер заказа"}, ...cards);

    function open(order) {
        const results = readOrder(order.id, opened);
        opened = [...opened, order.id].slice(-6);
        const achieved = [
            order.mine && "own",
            results.VULNERABLE.effect && "foreign",
            (results.VULNERABLE.alarm || results.PROTECTED.alarm) && "alarm",
        ].filter(Boolean);
        const summary = order.mine ? "Свой заказ открылся в обоих магазинах. Так и должно быть."
            : results.VULNERABLE.effect
                ? "Один и тот же запрос. Без защиты магазин показал покупку " + order.owner + ", с защитой ответил так, будто заказа нет."
                : "Несуществующий заказ и чужой заказ с защитой выглядят одинаково: 404. Перебором не узнать, какие номера заняты.";
        stage.send(results, (mode, result) => [result.order ? slip(result.order) : answer(result.status, "Заказ не найден")], summary, achieved);
    }
}

function slip(order) {
    return el("dl", {class: "slip" + (order.mine ? "" : " leaked")},
        pair("Заказ", "№ " + order.id), pair("Покупатель", order.owner), pair("Товар", order.item), pair("Сумма", money(order.total)));
}

function stuffingBench(stage) {
    const count = el("input", {id: "sim-attempts", type: "range", min: "5", max: "200", step: "5", value: "60"});
    const output = el("output", {for: "sim-attempts", class: "numbers"}, plural(60, "попытка", "попытки", "попыток"));
    const early = el("input", {id: "sim-early", type: "checkbox"});
    count.addEventListener("input", () => { output.textContent = plural(Number(count.value), "попытка", "попытки", "попыток"); });
    stage.idle(waiting("POST /auth/login"), () => [hint("Здесь появится каждая попытка входа")]);

    return el("div", {class: "control-row"},
        el("div", {class: "range-field"}, el("label", {for: "sim-attempts"}, "Сколько пар проверить"), count, output),
        el("label", {class: "check"}, early, "Верная пара стоит четвёртой в списке"),
        iconButton("play", "Начать подбор", run, "button primary"));

    function run() {
        const results = stuffing(Number(count.value), early.checked);
        const {VULNERABLE: open, PROTECTED: shut} = results;
        const achieved = [
            Number(count.value) === 200 && "run",
            !open.alarm && !shut.alarm && "quiet",
            shut.effect && "early",
        ].filter(Boolean);
        const summary = shut.effect
            ? "Верная пара попалась раньше, чем накопились ошибки. Лимит сдержал перебор, но первый вход не остановил."
            : open.effect ? "Без лимита перебор дошёл до верных паролей. С лимитом после восьми ошибок магазин отвечает 429 и пароль уже не проверяет."
                : "До верных паролей перебор не дошёл. Увеличьте число попыток.";
        stage.send(results, (mode, result) => [attempts(result)], summary, achieved);
    }
}

function attempts({cells, totals}) {
    const labels = [["hit", "вход удался"], ["miss", "неверный пароль"], ["limited", "остановлено лимитом"]];
    return el("div", null,
        el("div", {class: "attempts", role: "img", "aria-label": labels.map(([key, label]) => label + ": " + totals[key]).join(", ")},
            ...cells.map(cell => el("i", {class: cell}))),
        el("ul", {class: "attempts-legend"}, ...labels.filter(([key]) => totals[key]).map(([key, label]) =>
            el("li", null, el("i", {class: key}), el("span", {class: "numbers"}, totals[key]), " ", label))));
}

function searchBench(stage) {
    const input = el("input", {id: "sim-query", type: "text", maxlength: "120", autocomplete: "off", spellcheck: "false", value: "lamp"});
    const presets = [["lamp", "Обычный поиск"], ["it's", "Апостроф"], ["' OR published = false --", "Своё условие"]];
    const form = el("form", {class: "control-row"},
        el("div", {class: "field grow"}, el("label", {for: "sim-query"}, "Текст поиска"), input),
        el("button", {type: "submit", class: "button primary"}, icon("play"), el("span", null, "Искать")));
    const preview = results => mode => [sqlLine(results[mode].sql)];

    form.addEventListener("submit", event => {
        event.preventDefault();
        run();
    });
    input.addEventListener("input", refresh);
    refresh();
    return el("div", {class: "stack"}, form, el("div", {class: "preset-row"}, el("span", {class: "muted"}, "Попробуйте:"),
        ...presets.map(([value, label]) => button(label, () => {
            input.value = value;
            run();
        }, "chip"))));

    function refresh() {
        stage.idle(waiting("GET /products?q=..."), preview(searchCatalog(input.value)));
    }

    function run() {
        const results = searchCatalog(input.value);
        const {VULNERABLE: open} = results;
        const attack = input.value.includes("'");
        const achieved = [
            !attack && open.products.some(product => product.name.includes("Lamp")) && open.products.length === 1 && "plain",
            open.status === 500 && "broken",
            open.effect && "leak",
        ].filter(Boolean);
        const summary = open.effect ? "Апостроф закрыл строку, и ваше условие стало частью команды. В магазине с защитой параметр остался просто текстом."
            : open.status === 500 ? "База не смогла прочитать команду. Это подсказка, что ввод попал в SQL, но данные не раскрыты."
                : "Обычный ввод даёт одинаковую выдачу. Разница появится, когда текст начнёт притворяться командой.";
        stage.send(results, (mode, result) => [sqlLine(result.sql), result.status === 500
            ? answer(500, "Ошибка в SQL-запросе")
            : el("ul", {class: "goods"}, ...(result.products.length
                ? result.products.map(product => el("li", {class: product.published ? null : "leaked"}, product.name))
                : [el("li", {class: "muted"}, "Ничего не найдено")]))], summary, achieved);
    }
}

function sqlLine(parts) {
    return el("code", {class: "sql"}, ...parts.map(part => el("span", {class: "sql-" + part.kind}, part.text)));
}

function replayBench(stage) {
    let state = emptyCheckout;
    let number = 1;
    const first = iconButton("cart", "Оформить заказ", () => run("first"), "button primary");
    const same = iconButton("repeat", "Отправить ещё раз", () => run("same"));
    const fresh = iconButton("key", "Та же корзина, новый ключ", () => run("fresh"));
    const reset = button("Начать заново", clear, "quiet");
    clear();
    return el("div", {class: "control-row"}, first, same, fresh, reset);

    function clear() {
        state = emptyCheckout;
        number = 1;
        sync();
        stage.idle(waiting("POST /orders"), () => [hint("Здесь появятся заказы из базы")]);
    }

    function sync() {
        first.hidden = state.sent > 0;
        same.hidden = fresh.hidden = reset.hidden = state.sent === 0;
    }

    function run(kind) {
        if (kind === "fresh") number++;
        const results = checkout(state, "K-" + number);
        state = results.state;
        const shelves = {VULNERABLE: state.open, PROTECTED: state.shut};
        const focus = kind === "first";
        sync();
        if (focus) same.focus();
        const summary = kind === "first" ? "Заказ создан в обоих магазинах. Теперь представьте, что ответ потерялся."
            : kind === "same" ? "Статус одинаковый, 201. Но без защиты в базе " + plural(state.open.length, "заказ", "заказа", "заказов") + ", а с защитой всё ещё один."
                : "Ключ новый, поэтому по ключу повтор не узнать. Магазин с защитой заметил, что эта корзина уже оформлена.";
        stage.send(results, (mode, result) => [
            el("ul", {class: "shelf"}, ...shelves[mode].map((order, index) =>
                el("li", {class: index ? "extra" : null}, el("strong", {class: "numbers"}, "№ " + order.number), el("span", null, "ключ " + order.key)))),
            el("p", {class: "muted"}, result.status === 409 ? "Ответ 409: эта корзина уже оформлена"
                : result.replayed ? "Ответ 201 с заголовком Idempotency-Replayed: true" : "Ответ 201: создан заказ № " + result.order.number),
        ], summary, [kind]);
    }
}

function cartBench(stage) {
    let quantity = 1;
    const value = el("output", {class: "numbers", "aria-live": "polite"}, "1");
    const coupon = el("select", {id: "sim-coupon"}, ...coupons.map(item => el("option", {value: item.id}, item.label)));
    const price = el("select", {id: "sim-price"}, el("option", {value: "fair"}, "Честная"), el("option", {value: "one"}, "1 рубль"));
    const step = amount => () => {
        quantity = Math.max(-1, Math.min(100, quantity + amount));
        value.textContent = quantity;
    };
    stage.idle(waiting("POST /orders"), () => [hint("Здесь появится чек")]);

    return el("div", {class: "control-row"},
        el("div", {class: "field"}, el("span", {class: "field-label"}, cartItem.name + ", " + money(cartItem.price)),
            el("div", {class: "stepper-control", role: "group", "aria-label": "Количество"},
                button("-", step(-1), "button square"), value, button("+", step(1), "button square"))),
        el("div", {class: "field"}, el("label", {for: "sim-coupon"}, "Купон"), coupon),
        el("div", {class: "field"}, el("label", {for: "sim-price"}, "Сумма в запросе"), price),
        iconButton("cart", "Оформить", run, "button primary"));

    function run() {
        const results = buy({quantity, coupon: coupon.value, price: price.value});
        const {VULNERABLE: open, PROTECTED: shut} = results;
        const badCoupon = !coupons.find(item => item.id === coupon.value).valid;
        const achieved = [
            !open.effect && "fair", badCoupon && "coupon", price.value === "one" && open.effect && "price", quantity < 1 && "quantity",
        ].filter(Boolean);
        const summary = open.effect
            ? "Запрос составлен правильно, но нарушает правила магазина. " + shut.refusal + ": это знает только сам магазин."
            : "Честный заказ проходит одинаково. Защита не мешает покупателю.";
        stage.send(results, (mode, result) => [result.receipt ? receipt(result.receipt) : answer(result.status, result.refusal)], summary, achieved);
    }
}

function receipt({quantity, subtotal, coupon, discount, total}) {
    return el("dl", {class: "slip"},
        pair(cartItem.name, quantity + " шт."), pair("Стоимость", money(subtotal)),
        discount ? pair("Скидка " + coupon.percent + "%", money(-discount)) : null,
        pair("К оплате", money(total), total !== subtotal - discount ? "leaked" : "total"));
}

function pair(label, value, className) {
    return el("div", {class: className}, el("dt", null, label), el("dd", {class: "numbers"}, value));
}

function answer(status, text) {
    return el("p", {class: "answer"}, el("strong", {class: "numbers"}, status), text);
}

function hint(text) {
    return el("p", {class: "muted scene-hint"}, text);
}
