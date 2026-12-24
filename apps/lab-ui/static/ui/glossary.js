import {el} from "./dom.js";
import {placeFloating} from "./floating.js";

export const glossary = new Map([
    ["effect", ["Эффект", "Атака получила то, что хотела: чужие данные, лишний заказ, незаконную скидку. Эффект проверяют по данным, а не по статусу ответа."]],
    ["gateway", ["Gateway", "Входные ворота. Передаёт запрос в магазин и пишет журнал. Не знает, чей заказ и сколько стоит товар."]],
    ["detector", ["Detector", "Читает журналы и поднимает тревогу. Запросы не останавливает, поэтому тревога может быть и у неудачной атаки."]],
    ["case", ["Кейс", "Одна проверяемая цель, например один чужой заказ. Один и тот же кейс выполняется в обоих магазинах."]],
    ["episode", ["Эпизод", "Связанная серия запросов, которую Detector оценивает целиком. В одном эпизоде может быть несколько кейсов."]],
    ["incident", ["Тревога", "Запись Detector о подозрительной серии запросов. В контрактах называется инцидентом."]],
    ["recall", ["Полнота", "Какую долю атак Detector заметил. Считается по эпизодам. В отчётах пишут recall."]],
    ["precision", ["Точность", "Какая доля тревог пришлась на настоящие атаки. В отчётах пишут precision."]],
    ["fpr", ["Ложные тревоги", "Какую долю обычных покупателей Detector принял за атакующих. В отчётах пишут FPR."]],
    ["asr", ["Доля удавшихся атак", "Сколько атак дали эффект среди тех, где эффект удалось проверить. В отчётах пишут ASR."]],
    ["seed", ["Seed", "Число, из которого создаются тестовые данные: покупатели, заказы, пароли. То же число с той же датой данных повторит прогон в точности."]],
    ["base", ["Дата данных", "Момент, относительно которого создаются заказы и сроки купонов."]],
    ["slot", ["Один прогон за раз", "Стенд выполняет только один прогон. Следующий можно запустить, когда закончится текущий."]],
    ["cleanup", ["Очистка", "Подтверждает, что после прогона не осталось незавершённых операций и базу можно безопасно подготовить к следующему."]],
    ["open", ["Магазин без защиты", "Копия магазина с намеренными ошибками. В контрактах и отчётах называется VULNERABLE."]],
    ["shut", ["Магазин с защитой", "Такой же магазин, где проверки на месте. В контрактах и отчётах называется PROTECTED."]],
]);

let sequence = 0;
let opened = null;

window.addEventListener("scroll", event => {
    if (opened && event.target.contains(opened.mark)) opened.card.hidePopover();
}, {capture: true, passive: true});

export function term(key, label) {
    const [title, text] = glossary.get(key);
    const id = "term-" + (++sequence);
    const card = el("span", {id, popover: "auto", class: "term-card"}, el("strong", null, title), el("span", null, text));
    const mark = el("button", {type: "button", class: "term", popovertarget: id}, label ?? title);
    card.addEventListener("toggle", event => {
        if (event.newState === "open") {
            opened = {card, mark};
            placeFloating(card, mark.getBoundingClientRect());
        } else if (opened?.card === card) {
            opened = null;
        }
    });
    return el("span", {class: "term-box"}, mark, card);
}

export function glossaryList() {
    return el("dl", {class: "glossary"}, ...[...glossary.values()].map(([title, text]) =>
        el("div", null, el("dt", null, title), el("dd", null, text))));
}
