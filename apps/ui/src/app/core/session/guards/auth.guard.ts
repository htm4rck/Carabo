import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, map, of } from 'rxjs';
import { AuthService } from '../auth.service';

export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.isAuthenticated() ? true : inject(Router).createUrlTree(['/login']);
};
export const adminGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  if (!auth.isAuthenticated()) return inject(Router).createUrlTree(['/login']);
  return auth.canAdminister() ? true : inject(Router).createUrlTree(['/']);
};
export const supervisorGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  if (!auth.isAuthenticated()) return inject(Router).createUrlTree(['/login']);
  return auth.canSupervise() ? true : inject(Router).createUrlTree(['/documents']);
};

export const manualCaptureGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const denied = inject(Router).createUrlTree(['/documents']);
  const tenant = auth.session()?.tenantId;
  return auth.refreshBusinesses().pipe(
    map(() => (tenant === auth.session()?.tenantId && auth.canCaptureManually() ? true : denied)),
    catchError(() => of(denied)),
  );
};
