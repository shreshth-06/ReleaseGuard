export interface Page {
  path: string;
  title: string;
  icon: string;
}

export const navigation: { label: string; pages: Page[] }[] = [
  {
    label: 'Workspace',
    pages: [
      { path: '/', title: 'Overview', icon: '▦' },
      { path: '/projects', title: 'Projects', icon: '▣' },
      { path: '/requirements', title: 'Requirements', icon: '≡' },
      { path: '/test-cases', title: 'Test cases', icon: '☑' },
    ],
  },
  {
    label: 'Quality operations',
    pages: [
      { path: '/executions', title: 'Execution centre', icon: '▷' },
      { path: '/investigations', title: 'AI investigations', icon: '✧' },
      { path: '/bugs', title: 'Bug reports', icon: '◇' },
      { path: '/regression', title: 'Regression', icon: '↻' },
    ],
  },
  {
    label: 'Administration',
    pages: [
      { path: '/settings', title: 'Settings', icon: '⚙' },
    ],
  },
];

export const pages = navigation.flatMap((group) => group.pages);
