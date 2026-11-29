import { ApplicationConfig, LOCALE_ID, provideBrowserGlobalErrorListeners } from '@angular/core';
import { registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { TitleStrategy, provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';
import { authInterceptor } from './api.service';
import { I18nTitleStrategy, LANG, localeId } from './i18n/i18n';

registerLocaleData(localeFr);
// Langue du document (lecteurs d'écran, césure) : celle choisie dans la console.
if (typeof document !== 'undefined') document.documentElement.lang = LANG;

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    { provide: LOCALE_ID, useValue: localeId() },
    { provide: TitleStrategy, useClass: I18nTitleStrategy },
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withInterceptors([authInterceptor])),
  ],
};
