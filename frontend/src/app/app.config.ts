import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { provideSpartanHlm } from '@spartan-ng/helm/utils';

import { routes } from './app.routes';
import { authInterceptor } from './services/auth.interceptor';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    // withComponentInputBinding: route params (e.g. :infoHash) bind directly to a
    // component's input() signals.
    provideRouter(routes, withComponentInputBinding()),
    // authInterceptor attaches the bearer token (design_docs/0061) and redirects to /login
    // on a 401 - see its own doc comment.
    provideHttpClient(withXhr(), withInterceptors([authInterceptor])),
    // spartan/ui's own defaults for the copied Helm components (libs/ui) - see its doc comment.
    provideSpartanHlm(),
  ],
};
