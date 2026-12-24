import {finalStates} from "./dom.js";

export const maxNameLength = 100;
export const maxSeed = 2147483647;

export function validateStart(values, available) {
    const errors = {};
    const families = values.families ?? [];
    if (!families.length) {
        errors.families = "Выберите хотя бы одно семейство атак.";
    } else if (new Set(families).size !== families.length) {
        errors.families = "Семейства не должны повторяться.";
    } else if (families.length > 5 || families.some(family => !available.includes(family))) {
        errors.families = "Выбраны семейства, которых нет в каталоге Control.";
    }

    if ((values.name ?? "").trim().length > maxNameLength) {
        errors.name = "Название не длиннее " + maxNameLength + " символов.";
    }

    const seed = (values.seed ?? "").trim();
    if (seed && (!/^\d+$/.test(seed) || Number(seed) > maxSeed)) {
        errors.seed = "Укажите целое число от 0 до " + maxSeed + ".";
    }

    if (values.businessTimeBase && Number.isNaN(Date.parse(values.businessTimeBase))) {
        errors.businessTimeBase = "Укажите дату и время версии данных.";
    }

    return errors;
}

export function resolveBase(values) {
    const input = values.businessTimeBase ?? "";
    if (!input) return "";
    if (values.originalBase && input === toLocalInput(values.originalBase)) return values.originalBase;
    const date = new Date(input);
    return Number.isNaN(date.getTime()) ? "" : date.toISOString();
}

export function startRequest(values) {
    const body = {families: [...values.families]};
    const name = values.name.trim();
    const seed = values.seed.trim();
    const base = resolveBase(values);
    if (name) body.name = name;
    if (seed) body.seed = Number(seed);
    if (base) body.businessTimeBase = base;
    return body;
}

export function toLocalInput(value) {
    const date = new Date(value);
    if (!value || Number.isNaN(date.getTime())) return "";
    const pad = number => String(number).padStart(2, "0");
    return date.getFullYear() + "-" + pad(date.getMonth() + 1) + "-" + pad(date.getDate())
        + "T" + pad(date.getHours()) + ":" + pad(date.getMinutes());
}

export function activeTrial(items) {
    return (items ?? []).find(trial => !finalStates.has(trial.state)) ?? null;
}

export function isKeyConflict(title) {
    return /idempotency/i.test(title ?? "");
}

export function conflictMessage(title) {
    return isKeyConflict(title)
        ? "Ключ запуска использован с другими параметрами."
        : "Уже выполняется другая проверка.";
}
