interface Tick {
  second: number;
  sentAt: string;
}

const start = document.querySelector<HTMLButtonElement>('#start');
const log = document.querySelector<HTMLPreElement>('#log');

start?.addEventListener('click', () => {
  const source = new EventSource('/api/dev/ticks');
  source.addEventListener('tick', (event) => {
    const { second, sentAt } = JSON.parse(event.data) as Tick;
    if (log) log.textContent += `${second}s sent=${sentAt} received=${new Date().toISOString()}\n`;
  });
  source.addEventListener('error', () => source.close());
});
