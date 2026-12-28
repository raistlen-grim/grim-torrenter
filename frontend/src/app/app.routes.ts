import { Routes } from '@angular/router';

import { authGuard } from './services/auth.guard';
import { unsavedChangesGuard } from './services/unsaved-changes.guard';

/**
 * The login page stands alone; every other place is a child of the Shell, which draws the
 * header and the phone bottom bar around it. authGuard runs on entering the shell and again on
 * every move between its children. See design_docs/0108.
 *
 * The Inbox is the home page.
 */
export const routes: Routes = [
  {
    path: 'login',
    title: 'Log in · GrimTorrenter',
    loadComponent: () => import('./login-page/login-page').then((m) => m.LoginPage),
  },
  {
    path: '',
    canActivate: [authGuard],
    canActivateChild: [authGuard],
    loadComponent: () => import('./shell/shell').then((m) => m.Shell),
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'inbox' },
      {
        path: 'inbox',
        title: 'Inbox · GrimTorrenter',
        loadComponent: () => import('./inbox-page/inbox-page').then((m) => m.InboxPage),
      },
      {
        path: 'library',
        title: 'Library · GrimTorrenter',
        loadComponent: () => import('./library/library-page').then((m) => m.LibraryPage),
      },
      {
        path: 'torrents/:infoHash',
        title: 'Torrent · GrimTorrenter',
        loadComponent: () => import('./torrent-page/torrent-page').then((m) => m.TorrentPage),
      },
      {
        path: 'add',
        title: 'Add torrents · GrimTorrenter',
        loadComponent: () => import('./add-page/add-page').then((m) => m.AddPage),
      },
      {
        path: 'engine',
        title: 'Engine · GrimTorrenter',
        loadComponent: () => import('./engine-page/engine-page').then((m) => m.EnginePage),
      },
      {
        path: 'activity',
        title: 'Activity · GrimTorrenter',
        loadComponent: () =>
          import('./activity-page/activity-page').then((m) => m.ActivityPage),
      },
      {
        path: 'settings',
        title: 'Settings · GrimTorrenter',
        loadComponent: () =>
          import('./settings-page/settings-page').then((m) => m.SettingsPage),
        canDeactivate: [unsavedChangesGuard],
      },
      {
        path: 'more',
        title: 'More · GrimTorrenter',
        loadComponent: () => import('./more-page/more-page').then((m) => m.MorePage),
      },
    ],
  },
  { path: '**', redirectTo: '' },
];
