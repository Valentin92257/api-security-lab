import {badge} from "./dom.js";

const effects = new Map([
    ["EFFECT_OBSERVED", ["Эффект есть", "danger"]],
    ["EFFECT_NOT_OBSERVED", ["Эффекта нет", "okay"]],
    ["INCONCLUSIVE", ["Нет вывода", "warn"]],
]);
const gateway = new Map([
    ["FORWARDED", ["Пропущен", "active"]],
    ["BLOCKED", ["Заблокирован", "active"]],
    ["UNKNOWN", ["Недостаточно записей", "warn"]],
]);
const detector = new Map([
    ["DETECTED", ["Обнаружен", "okay"]],
    ["MISSED", ["Пропущен", "danger"]],
    ["FALSE_POSITIVE", ["Ложное срабатывание", "danger"]],
    ["CLEAN", ["Без срабатывания", "neutral"]],
    ["INCONCLUSIVE", ["Нет вывода", "warn"]],
]);

export const effectBadge = value => badge(...(effects.get(value) ?? ["Нет данных"]));
export const gatewayBadge = value => badge(...(gateway.get(value) ?? ["Нет данных"]));
export const detectorBadge = value => badge(...(detector.get(value) ?? ["Нет данных"]));
