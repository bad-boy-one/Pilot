'use strict';

const iconPaths = {
    back: 'm14 5-7 7 7 7',
    search: 'M17 10.5a6.5 6.5 0 1 1-13 0 6.5 6.5 0 0 1 13 0Zm-2 5 6 6',
    settings: 'm9.6 4 .7-1.5h3.4l.7 1.5 2 .9 1.6-.3 1.8 3-1.1 1.3.2 2.1 1.3 1.2-1.1 3.3-1.8.2-1.6 1.4-.4 1.8-3.4.7-1.1-1.4-2.1-.3-1.5.9-2.5-2.4.8-1.6-.4-2.1L3.8 12l.6-3.4 1.7-.5L7.5 6l.1-1.7ZM15 11.5a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z',
    home: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-6-3-2 4-4 2 2-4 4-2Z',
    rank: 'M3 20h18M5 16V9h4v7m2 0V4h4v12m2 0v-5h3v5',
    saved: 'M6 5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v16l-6-4-6 4Z',
    film: 'M3 9h18v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2ZM3 9l-.5-4 17-3 .6 4L3 9Zm4-5 2 3m3-4 2 3',
    sun: 'M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0Zm-4-10v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
    moon: 'M20.5 14.5A9 9 0 0 1 9.5 3.4a9 9 0 1 0 11 11.1Z',
    system: 'M20 12a8 8 0 1 1-16 0 8 8 0 0 1 16 0Zm-8-8v16',
    layers: 'm3 8 9-5 9 5-9 5-9-5Zm0 4 9 5 9-5M3 16l9 5 9-5',
    cloud: 'M6 18a4.5 4.5 0 0 1-.5-9A6.5 6.5 0 0 1 18 8a5 5 0 0 1 0 10Z',
    globe: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18Z',
    play: 'm8 4 12 8-12 8Z',
    external: 'M13 4h7v7m0-7L10 14m-1-9H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4',
    check: 'm5 12 4 4L19 6',
    up: 'm6 15 6-6 6 6',
    down: 'm6 9 6 6 6-6',
    alert: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-9-5v6m0 3v.2'
};

function icon(name) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('focusable', 'false');
    svg.setAttribute('class', 'icon');
    const path = document.createElementNS(ns, 'path');
    path.setAttribute('d', iconPaths[name]);
    svg.append(path);
    return svg;
}

function iconAction(label, name, action, cls = '') {
    const button = btn(label, action, cls);
    button.prepend(icon(name));
    return button;
}

function emptyState(name, heading, message, action) {
    const box = node('div', '', 'empty-state');
    box.append(icon(name), node('strong', heading));
    if (message) box.append(node('p', message));
    if (action) box.append(action);
    return box;
}

function searchField(input) {
    return add(node('div', '', 'search-field'), icon('search'), input);
}

function selection(values, current, label, onSelect, cls) {
    const group = node('div', '', cls);
    group.setAttribute('role', 'group');
    group.setAttribute('aria-label', label);
    for (const [value, text] of Object.entries(values)) {
        const choice = btn(text, () => onSelect(value));
        choice.setAttribute('aria-pressed', String(value === current));
        group.append(choice);
    }
    return group;
}
