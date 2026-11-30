const gallery = document.querySelector('[data-gallery]');
const tablist = gallery.querySelector('.gallery-items');
const tabs = [...tablist.querySelectorAll('[data-show]')];
const panels = tabs.map(tab => document.getElementById(tab.dataset.show));

tablist.setAttribute('role', 'tablist');

function selectTab(index) {
  tabs.forEach((tab, position) => {
    const selected = index === position;
    tab.setAttribute('aria-selected', String(selected));
    tab.tabIndex = selected ? 0 : -1;
    panels[position].hidden = !selected;
  });
}

tabs.forEach((tab, index) => {
  tab.setAttribute('role', 'tab');
  tab.setAttribute('aria-label', tab.querySelector('.option-title').textContent);

  const panel = panels[index];
  panel.setAttribute('role', 'tabpanel');
  panel.setAttribute('aria-labelledby', tab.id);
  panel.tabIndex = 0;

  const caption = document.createElement('p');
  caption.className = 'gallery-panel-caption';
  caption.textContent = tab.querySelector('.option-description').textContent;
  panel.querySelector('figcaption').append(caption);

  tab.addEventListener('click', () => selectTab(index));
  tab.addEventListener('keydown', event => {
    const next = {
      ArrowRight: (index + 1) % tabs.length,
      ArrowDown: (index + 1) % tabs.length,
      ArrowLeft: (index + tabs.length - 1) % tabs.length,
      ArrowUp: (index + tabs.length - 1) % tabs.length,
      Home: 0,
      End: tabs.length - 1,
    }[event.key];
    if (next === undefined) return;
    event.preventDefault();
    selectTab(next);
    tabs[next].focus();
  });
});

selectTab(0);

const languageMenu = document.querySelector('.language-switch');
languageMenu.addEventListener('keydown', event => {
  if (event.key === 'Escape' && languageMenu.open) {
    languageMenu.open = false;
    languageMenu.querySelector('summary').focus();
  }
});
