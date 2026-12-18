import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  Component,
  inject,
  DestroyRef,
  ChangeDetectionStrategy,
  ChangeDetectorRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule, NgForm } from '@angular/forms';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatDividerModule } from '@angular/material/divider';
import { Router } from '@angular/router';
import { finalize, type Observable } from 'rxjs';
import { SessionContextService } from '../../../core/session/session-context.service';
import { EmitApi } from '../data-access/emit-api.service';
import {
  createEmission,
  newEmitForm,
  newLine,
  restoreEmission,
  type EmissionResult,
  type ManualEmission,
} from '../domain/manual-emission';

@Component({
  selector: 'app-emit',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    MatCardModule,
    MatIconModule,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    MatDividerModule,
  ],
  templateUrl: './emit.component.html',
  // eslint-disable-next-line @angular-eslint/prefer-on-push-component-change-detection -- Preserve pre-v22 async rendering during this framework migration.
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './emit.component.scss',
})
export class EmitComponent {
  private readonly destroyRef = inject(DestroyRef);
  private readonly session = inject(SessionContextService);
  private readonly api = inject(EmitApi);
  private readonly router = inject(Router);
  private readonly cdr = inject(ChangeDetectorRef);
  private storageKey = '';

  emitting = false;
  storageFailed = false;
  form = newEmitForm();
  pending: ManualEmission | null = null;
  result: EmissionResult | null = null;
  message = '';

  get subtotal(): number {
    return this.form.lines.reduce(
      (sum, l) => sum + (l.quantity * l.unitPrice - (l.discount ?? 0)),
      0,
    );
  }
  get igv(): number {
    return this.subtotal * 0.18;
  }
  get total(): number {
    return this.subtotal + this.igv;
  }

  constructor() {
    this.session.changes$.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((context) => {
      const key =
        context.userCode && context.businessCode
          ? JSON.stringify([
              'carabo.manual-emission.v1',
              context.environment,
              context.businessCode,
              context.userCode,
            ])
          : '';
      this.emitting = false;
      if (this.storageKey === key) return;
      this.storageKey = key;
      this.newDocument();
      this.storageFailed = false;
      if (!key) return;
      try {
        const stored = sessionStorage.getItem(key);
        if (stored) {
          this.pending = restoreEmission(stored);
          this.form = { ...this.pending, reference: this.pending.reference ?? this.form.reference };
        }
      } catch {
        this.storageFailed = true;
        this.message = 'No se pudo recuperar la intención guardada en esta pestaña.';
      }
      this.cdr.markForCheck();
    });
  }

  addLine() {
    this.form.lines.push(newLine());
  }

  removeLine(i: number) {
    this.form.lines.splice(i, 1);
  }

  emit(controls: NgForm) {
    if (controls.invalid || this.emitting || this.pending || this.result || this.storageFailed)
      return;
    if (!this.storageKey) {
      this.message = 'Selecciona una empresa activa antes de emitir.';
      return;
    }
    const payload = createEmission(this.form, crypto.randomUUID());
    if (!payload) {
      this.message =
        'Revisa la serie, el correlativo, las líneas y los datos del comprobante de referencia.';
      return;
    }
    try {
      sessionStorage.setItem(this.storageKey, JSON.stringify(payload));
    } catch {
      this.message = 'No se pudo guardar la intención. Verifica el almacenamiento de esta pestaña.';
      return;
    }
    this.pending = payload;
    this.resend();
  }

  resend() {
    if (!this.pending || this.emitting || this.storageFailed) return;
    this.resolve(this.api.emitDocument(this.pending), false);
  }

  check() {
    if (!this.pending || this.emitting || this.storageFailed) return;
    this.resolve(this.api.findEmission(this.pending.externalId), true);
  }

  newDocument() {
    this.form = newEmitForm();
    this.pending = null;
    this.result = null;
    this.message = '';
  }

  openDocuments() {
    return this.router.navigate(['/documents']);
  }

  private resolve(request: Observable<EmissionResult>, lookup: boolean) {
    const snapshot = this.session.snapshot();
    const externalId = this.pending?.externalId;
    this.emitting = true;
    this.message = '';
    request
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (this.session.isCurrent(snapshot)) {
            this.emitting = false;
            this.cdr.markForCheck();
          }
        }),
      )
      .subscribe({
        next: (result) => {
          if (!this.session.isCurrent(snapshot)) return;
          if (!result.id || result.externalId !== externalId) {
            this.message =
              'La respuesta no confirmó esta intención. Consulta su estado antes de continuar.';
            return;
          }
          this.clearPending();
          this.result = result;
        },
        error: (error: unknown) => {
          if (!this.session.isCurrent(snapshot)) return;
          if (
            error instanceof HttpErrorResponse &&
            !lookup &&
            error.status === 422 &&
            error.error?.status === 'VALIDATION_ERROR' &&
            error.error.externalId === externalId
          ) {
            this.clearPending();
            this.message = error.error.sunatResponse || 'Corrige los datos marcados por Carabo.';
            return;
          }
          this.message =
            lookup && error instanceof HttpErrorResponse && error.status === 404
              ? 'La intención aún no aparece en Carabo. Puedes reenviar la misma solicitud.'
              : 'No se confirmó el resultado. Consulta el estado o reenvía esta misma intención.';
        },
      });
  }

  private clearPending() {
    try {
      sessionStorage.removeItem(this.storageKey);
    } catch {
      this.storageFailed = true;
    }
    this.pending = null;
  }
}
