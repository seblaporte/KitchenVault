import { Component, Inject, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { catchError, EMPTY, interval, of, Subscription, switchMap, startWith } from 'rxjs';
import { NgIconComponent, provideIcons } from '@ng-icons/core';
import { heroArrowPath } from '@ng-icons/heroicons/outline';
import { BASE_PATH } from '@KitchenVault/api-client';
import { RecipeListsSettingsComponent } from './recipe-lists-settings/recipe-lists-settings.component';
import { ToastService } from '../shared/toast/toast.service';
import { AiErrorCode, aiErrorLabel } from '../shared/ai-error';

interface SyncRun {
  id: string;
  startedAt: string;
  completedAt?: string;
  status: 'RUNNING' | 'SUCCESS' | 'PARTIAL' | 'FAILED';
  collectionsSynced?: number;
  recipesSynced?: number;
  errorMessage?: string;
}

interface PlannerVariety {
  windowDays: number;
  plannedMeals: number;
  distinctRecipes: number;
  mealCatalogSize: number;
}

interface EmbeddingIndexRun {
  startedAt: string;
  completedAt?: string;
  status: 'RUNNING' | 'SUCCESS' | 'FAILED';
  indexedRecipes?: number;
  errorCode?: AiErrorCode | null;
  errorMessage?: string | null;
}

interface EmbeddingIndexStatus {
  indexedRecipes: number;
  recipeCount: number;
  lastRun?: EmbeddingIndexRun;
}

interface AdminStats {
  recipeCount: number;
  collectionCount: number;
  lastSuccessfulSyncAt?: string;
  plannerVariety?: PlannerVariety;
  embeddingIndex?: EmbeddingIndexStatus;
}

@Component({
  selector: 'app-admin',
  standalone: true,
  imports: [CommonModule, NgIconComponent, RecipeListsSettingsComponent],
  providers: [provideIcons({ heroArrowPath })],
  template: `
    <div class="space-y-8">
      <h1 class="text-2xl font-semibold tracking-tight text-stone-900 dark:text-stone-100">Administration</h1>

      <!-- Stats cards -->
      <section aria-labelledby="stats-heading">
        <h2 id="stats-heading" class="sr-only">Statistiques de la base de données</h2>
        <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <div class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6">
            <p class="text-sm font-medium text-stone-500 dark:text-stone-400">Recettes en base</p>
            <p class="mt-2 text-3xl font-semibold text-stone-900 dark:text-stone-100" aria-live="polite">
              {{ stats()?.recipeCount ?? '—' }}
            </p>
          </div>
          <div class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6">
            <p class="text-sm font-medium text-stone-500 dark:text-stone-400">Collections</p>
            <p class="mt-2 text-3xl font-semibold text-stone-900 dark:text-stone-100" aria-live="polite">
              {{ stats()?.collectionCount ?? '—' }}
            </p>
          </div>
          <div class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6">
            <p class="text-sm font-medium text-stone-500 dark:text-stone-400">Dernière sync réussie</p>
            <p class="mt-2 text-sm font-medium text-stone-900 dark:text-stone-100" aria-live="polite">
              {{ formatDate(stats()?.lastSuccessfulSyncAt) }}
            </p>
          </div>
          <div
            class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6"
            data-testid="planner-variety"
          >
            <p class="text-sm font-medium text-stone-500 dark:text-stone-400">Variété des menus</p>
            @if (stats()?.plannerVariety; as variety) {
              @if (variety.plannedMeals > 0) {
                <p class="mt-2 text-3xl font-semibold text-stone-900 dark:text-stone-100" aria-live="polite">
                  {{ variety.distinctRecipes }}
                  <span class="text-sm font-medium text-stone-500 dark:text-stone-400">recettes différentes</span>
                </p>
                <p class="mt-1 text-xs text-stone-500 dark:text-stone-400">
                  pour {{ variety.plannedMeals }} repas sur {{ variety.windowDays / 7 }} semaines
                  · {{ catalogCoverage(variety) }} % du catalogue de plats
                </p>
              } @else {
                <p class="mt-2 text-sm font-medium text-stone-900 dark:text-stone-100" aria-live="polite">
                  Aucun repas planifié sur {{ variety.windowDays / 7 }} semaines
                </p>
              }
            } @else {
              <p class="mt-2 text-3xl font-semibold text-stone-900 dark:text-stone-100">—</p>
            }
          </div>
        </div>
      </section>

      <!-- Sync control -->
      <section
        class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6"
        aria-labelledby="sync-heading"
      >
        <div class="flex items-start justify-between gap-4">
          <div>
            <h2 id="sync-heading" class="text-base font-semibold text-stone-900 dark:text-stone-100">
              Synchronisation Cookidoo
            </h2>
            <p class="mt-1 text-sm text-stone-500 dark:text-stone-400">
              Déclenche la récupération des recettes et collections depuis Cookidoo.
            </p>
          </div>
          <button
            type="button"
            (click)="triggerSync()"
            [disabled]="isSyncing()"
            class="inline-flex items-center gap-2 rounded-lg bg-forest-600 px-4 py-2 text-sm
                   font-medium text-white hover:bg-forest-700 cursor-pointer disabled:opacity-50
                   disabled:cursor-not-allowed transition-colors
                   focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-forest-600"
            [attr.aria-busy]="isSyncing()"
            aria-label="Lancer une synchronisation manuelle"
          >
            @if (isSyncing()) {
              <ng-icon name="heroArrowPath" class="h-4 w-4 animate-spin" aria-hidden="true" />
              Synchronisation…
            } @else {
              Synchroniser
            }
          </button>
        </div>

        <!-- Latest sync status -->
        @if (latestSync()) {
          <div class="mt-6 rounded-lg bg-stone-50 dark:bg-stone-800 p-4" role="status" aria-live="polite">
            <div class="flex items-center justify-between">
              <div class="flex items-center gap-3">
                <span
                  class="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium"
                  [ngClass]="statusClass(latestSync()!.status)"
                  [attr.aria-label]="'Statut : ' + latestSync()!.status"
                >
                  {{ latestSync()!.status }}
                </span>
                <span class="text-sm text-stone-700 dark:text-stone-300">
                  Démarrée {{ formatDate(latestSync()!.startedAt) }}
                </span>
              </div>
              @if (latestSync()!.completedAt) {
                <span class="text-sm text-stone-500 dark:text-stone-400">
                  Durée : {{ duration(latestSync()!.startedAt, latestSync()!.completedAt!) }}
                </span>
              }
            </div>

            @if (latestSync()!.status !== 'RUNNING' && latestSync()!.recipesSynced != null) {
              <div class="mt-3 flex gap-6 text-sm text-stone-600 dark:text-stone-400">
                <span>{{ latestSync()!.collectionsSynced }} collections</span>
                <span>{{ latestSync()!.recipesSynced }} recettes</span>
              </div>
            }

            @if (latestSync()!.errorMessage) {
              <p class="mt-3 text-sm text-red-600" role="alert">
                {{ latestSync()!.errorMessage }}
              </p>
            }
          </div>
        }
      </section>

      <!-- Embedding indexation -->
      <section
        class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6"
        aria-labelledby="indexing-heading"
      >
        <div class="flex items-start justify-between gap-4">
          <div>
            <h2 id="indexing-heading" class="text-base font-semibold text-stone-900 dark:text-stone-100">
              Indexation des embeddings
            </h2>
            <p class="mt-1 text-sm text-stone-500 dark:text-stone-400">
              Réindexe les embeddings de toutes les recettes sans relancer une synchronisation Cookidoo.
            </p>
          </div>
          <button
            type="button"
            (click)="triggerIndexation()"
            [disabled]="isIndexing()"
            class="inline-flex items-center gap-2 rounded-lg bg-forest-600 px-4 py-2 text-sm
                   font-medium text-white hover:bg-forest-700 cursor-pointer disabled:opacity-50
                   disabled:cursor-not-allowed transition-colors
                   focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-forest-600"
            [attr.aria-busy]="isIndexing()"
            aria-label="Lancer une indexation manuelle des embeddings"
          >
            @if (isIndexing()) {
              <ng-icon name="heroArrowPath" class="h-4 w-4 animate-spin" aria-hidden="true" />
              Indexation…
            } @else {
              Indexer
            }
          </button>
        </div>

        @if (stats()?.embeddingIndex; as index) {
          <div class="mt-6 rounded-lg bg-stone-50 dark:bg-stone-800 p-4 text-sm" data-testid="embedding-index"
               role="status" aria-live="polite">
            <p class="text-stone-700 dark:text-stone-300">
              <span class="font-semibold text-stone-900 dark:text-stone-100">{{ index.indexedRecipes }}</span>
              / {{ index.recipeCount }} recettes indexées
            </p>
            @if (index.indexedRecipes < index.recipeCount) {
              <p class="mt-1 text-amber-700 dark:text-amber-400">
                Index incomplet : la recherche sémantique ignore les recettes non indexées.
              </p>
            }
            @if (index.lastRun; as run) {
              <div class="mt-3 flex items-center gap-3">
                <span class="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium"
                      [ngClass]="statusClass(run.status)">
                  {{ run.status }}
                </span>
                <span class="text-stone-700 dark:text-stone-300">
                  Dernière indexation {{ formatDate(run.startedAt) }}
                </span>
              </div>
              @if (run.status === 'FAILED') {
                <p class="mt-3 text-red-600" role="alert" data-testid="embedding-index-error">
                  {{ aiErrorLabel(run.errorCode) ?? "L’indexation a échoué." }}
                </p>
                @if (run.errorMessage) {
                  <p class="mt-1 text-xs text-stone-500 dark:text-stone-400 break-all">{{ run.errorMessage }}</p>
                }
              }
            } @else {
              <p class="mt-1 text-stone-500 dark:text-stone-400">Aucune indexation enregistrée.</p>
            }
          </div>
        }
      </section>

      <!-- Listes de recettes -->
      <section
        class="rounded-xl border border-stone-200 dark:border-stone-700 bg-white dark:bg-stone-900 p-6"
        aria-labelledby="recipe-lists-heading"
      >
        <h2 id="recipe-lists-heading" class="text-base font-semibold text-stone-900 dark:text-stone-100">
          Listes de recettes
        </h2>
        <p class="mt-1 mb-4 text-sm text-stone-500 dark:text-stone-400">
          Personnalisez les libellés et rattachez chaque liste à une collection Cookidoo.
        </p>
        <app-recipe-lists-settings />
      </section>
    </div>
  `,
})
export class AdminComponent implements OnInit, OnDestroy {
  latestSync = signal<SyncRun | null>(null);
  stats = signal<AdminStats | null>(null);
  isSyncing = signal(false);
  isIndexing = signal(false);
  readonly aiErrorLabel = aiErrorLabel;

  private toast = inject(ToastService);

  private pollSubscription?: Subscription;

  constructor(private http: HttpClient, @Inject(BASE_PATH) private basePath: string) {}

  ngOnInit(): void {
    this.loadStats();
    this.startPolling();
  }

  ngOnDestroy(): void {
    this.pollSubscription?.unsubscribe();
  }

  triggerSync(): void {
    if (this.isSyncing()) return;
    this.isSyncing.set(true);

    this.http.post<SyncRun>(`${this.basePath}/api/v1/sync`, {}).subscribe({
      next: run => {
        this.latestSync.set(run);
      },
      error: err => {
        this.isSyncing.set(false);
        console.error('Sync trigger failed', err);
      },
    });
  }

  private startPolling(): void {
    this.pollSubscription = interval(5000)
      .pipe(
        startWith(0),
        switchMap(() =>
          this.http.get<SyncRun>(`${this.basePath}/api/v1/sync/latest`).pipe(
            catchError(err => {
              if (err.status === 404) return of(null);
              return EMPTY;
            })
          )
        )
      )
      .subscribe({
        next: run => {
          this.latestSync.set(run);
          this.isSyncing.set(run?.status === 'RUNNING');
          if (run && run.status !== 'RUNNING') {
            this.loadStats();
          }
        },
        error: () => this.isSyncing.set(false),
      });
  }

  triggerIndexation(): void {
    if (this.isIndexing()) return;
    this.isIndexing.set(true);
    this.http.post(`${this.basePath}/api/v1/embeddings/index`, {}).subscribe({
      next: () => {
        this.isIndexing.set(false);
        this.toast.show({
          type: 'success',
          title: 'Indexation démarrée',
          message: 'Son résultat s\'affiche dans ce bloc dès qu\'elle est terminée.',
        });
        this.loadStats();
      },
      error: err => {
        this.isIndexing.set(false);
        this.toast.show({ type: 'error', title: 'Erreur lors du déclenchement de l\'indexation' });
        console.error('Indexation trigger failed', err);
      },
    });
  }

  private loadStats(): void {
    this.http
      .get<AdminStats>(`${this.basePath}/api/v1/admin/stats`)
      .subscribe({ next: stats => this.stats.set(stats) });
  }

  statusClass(status: string): Record<string, boolean> {
    return {
      'bg-amber-100 text-amber-800': status === 'RUNNING',
      'bg-emerald-100 text-emerald-800': status === 'SUCCESS',
      'bg-red-100 text-red-800': status === 'FAILED',
      'bg-orange-100 text-orange-800': status === 'PARTIAL',
    };
  }

  /** Part du catalogue de plats servie au moins une fois sur la fenêtre, arrondie à l'entier. */
  catalogCoverage(variety: PlannerVariety): number {
    if (variety.mealCatalogSize <= 0) return 0;
    return Math.round((100 * variety.distinctRecipes) / variety.mealCatalogSize);
  }

  formatDate(iso?: string): string {
    if (!iso) return '—';
    return new Intl.DateTimeFormat('fr-FR', {
      dateStyle: 'short',
      timeStyle: 'short',
    }).format(new Date(iso));
  }

  duration(start: string, end: string): string {
    const secs = Math.round((new Date(end).getTime() - new Date(start).getTime()) / 1000);
    if (secs < 60) return `${secs}s`;
    return `${Math.floor(secs / 60)}m ${secs % 60}s`;
  }
}
