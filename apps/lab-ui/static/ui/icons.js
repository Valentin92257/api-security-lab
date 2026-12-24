const namespace = "http://www.w3.org/2000/svg";

const shapes = {
    person: ["M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z", "M4.5 20c.8-4 3.8-6 7.500-6s6.700 2 7.500 6"],
    gate: ["M5 20V6M19 20V6", "M3 6h18", "M5 11h14"],
    gateStop: ["M5 20V6M19 20V6", "M3 6h18", "M5 9.500l14 7M19 9.500l-14 7"],
    lockOpen: ["M6 11h12v9H6z", "M8.500 11V7.500a3.500 3.500 0 0 1 6.700-1.400"],
    lockShut: ["M6 11h12v9H6z", "M8.500 11V7.500a3.500 3.500 0 0 1 7 0V11"],
    bell: ["M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15z", "M10 20.500h4"],
    bellOff: ["M7.500 8A6 6 0 0 1 18 11v4M6 11.500v5l-1.500 1.500H17", "M4 4l16 16"],
    check: ["M5 12.500l4.500 4.500L19 7.500"],
    cross: ["M6.500 6.500l11 11M17.500 6.500l-11 11"],
    question: ["M8.500 9a3.500 3.500 0 1 1 5.200 3.100c-1.100.6-1.700 1.200-1.700 2.400", "M12 18.200v.1"],
    breach: ["M12 3.500v9", "M12 17.500v.1"],
    stop: ["M7 7h10v10H7z"],
    clock: ["M12 20a8 8 0 1 0 0-16 8 8 0 0 0 0 16Z", "M12 8v4.500l3 1.500"],
    spin: ["M12 4a8 8 0 1 1-8 8"],
    play: ["M8 5.500v13l10.500-6.500z"],
    pause: ["M8.500 6v12M15.500 6v12"],
    repeat: ["M5 9a7.500 7.500 0 0 1 13-1.500L20 10", "M20 5v5h-5", "M19 15a7.500 7.500 0 0 1-13 1.500L4 14", "M4 19v-5h5"],
    copy: ["M9 9h10v11H9z", "M15 9V5H5v11h4"],
    chevron: ["M9 6l6 6-6 6"],
    key: ["M8.500 18a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z", "M11.500 11.200L19 4M16 7l2.500 2.500"],
    quote: ["M9.500 6v4.500c0 2.500-1.300 4-3.500 4.500M18 6v4.500c0 2.500-1.300 4-3.500 4.500"],
    cart: ["M4 5h2.500l2 10h9l2-7H7.500", "M10 19.500v.1M16.500 19.500v.1"],
    folder: ["M4 6h6l2 2.500h8V19H4z"],
    download: ["M12 4v11M7.500 11l4.500 4.500 4.500-4.500", "M5 20h14"],
};

export const familyIcons = {
    BOLA: "folder", CREDENTIAL_STUFFING: "key", INJECTION: "quote", REPLAY: "repeat", BUSINESS_LOGIC: "cart",
};

export function svg(tag, attrs, ...children) {
    const element = document.createElementNS(namespace, tag);
    for (const [key, value] of Object.entries(attrs ?? {})) {
        if (value != null) element.setAttribute(key, value);
    }
    element.append(...children.flat().filter(child => child != null));
    return element;
}

export function icon(name) {
    return svg("svg", {viewBox: "0 0 24 24", class: "icon icon-" + name, "aria-hidden": "true"},
        ...(shapes[name] ?? shapes.question).map(d => svg("path", {d})));
}
