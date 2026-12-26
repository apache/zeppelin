/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { CdkPortalOutlet } from '@angular/cdk/portal';
import {
  AfterViewInit,
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  ElementRef,
  EventEmitter,
  Injector,
  Input,
  OnDestroy,
  OnInit,
  Output,
  ViewChild,
  ViewContainerRef
} from '@angular/core';
import { DomSanitizer, SafeHtml, SafeUrl } from '@angular/platform-browser';
import { AnsiUp } from 'ansi_up';
import * as hljs from 'highlight.js';
import { NzResizeEvent } from 'ng-zorro-antd/resizable';
import { Subject, Subscription } from 'rxjs';
import { takeUntil } from 'rxjs/operators';
import { utils, writeFile, WritingOptions } from 'xlsx';

import {
  DatasetType,
  GraphConfig,
  ParagraphConfigResult,
  ParagraphIResultsMsgItem,
  VisualizationLineChart,
  VisualizationMode,
  VisualizationMultiBarChart,
  VisualizationScatterChart,
  VisualizationStackedAreaChart
} from '@zeppelin/sdk';

import { DynamicTemplate, NgZService, RuntimeCompilerService } from '@zeppelin/services';
import { getTableColumnKeys, TableData, Visualization, VisualizationConstructor } from '@zeppelin/visualization';
import {
  AreaChartVisualization,
  BarChartVisualization,
  LineChartVisualization,
  PieChartVisualization,
  ScatterChartVisualization,
  TableVisualization
} from '@zeppelin/visualizations';

import { NotebookService } from '../../../../services/notebook.service';

interface TerminalAuthorizationRequest {
  type: string;
  noteId: string;
  paragraphId: string;
  challenge: string;
}

interface VisualizationItem {
  id: string;
  name: string;
  icon: string;
  Class: VisualizationConstructor;
  instance: Visualization | undefined;
  changeSubscription: Subscription | null;
}

@Component({
  selector: 'zeppelin-notebook-paragraph-result',
  templateUrl: './result.component.html',
  styleUrls: ['./result.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class NotebookParagraphResultComponent implements OnInit, AfterViewInit, OnDestroy {
  @Input() result!: ParagraphIResultsMsgItem;
  @Input() config?: ParagraphConfigResult;
  @Input() id!: string;
  @Input() noteId?: string | null;
  @Input() published = false;
  @Input() currentCol?: number = 12;
  @Input() isPending!: boolean;
  @Output() readonly configChange = new EventEmitter<ParagraphConfigResult>();
  @Output() readonly sizeChange = new EventEmitter<NzResizeEvent>();
  @ViewChild(CdkPortalOutlet, { static: false }) portalOutlet!: CdkPortalOutlet;

  private destroy$ = new Subject<void>();
  private outputResetVersion = 0;
  datasetType = DatasetType;
  angularComponent: DynamicTemplate | null = null;
  innerHTML: string | SafeHtml = '';
  plainText: string | SafeHtml = '';
  imgData: string | SafeUrl = '';
  tableData = new TableData();
  frontEndError?: string;
  visualizations: VisualizationItem[] = [
    {
      id: 'table',
      name: 'Table',
      icon: 'table',
      Class: TableVisualization,
      changeSubscription: null,
      instance: undefined
    },
    {
      id: 'multiBarChart',
      name: 'Bar Chart',
      icon: 'bar-chart',
      Class: BarChartVisualization,
      changeSubscription: null,
      instance: undefined
    },
    {
      id: 'pieChart',
      name: 'Pie Chart',
      icon: 'pie-chart',
      Class: PieChartVisualization,
      changeSubscription: null,
      instance: undefined
    },
    {
      id: 'lineChart',
      name: 'Line Chart',
      icon: 'line-chart',
      Class: LineChartVisualization,
      changeSubscription: null,
      instance: undefined
    },
    {
      id: 'stackedAreaChart',
      name: 'Area Chart',
      icon: 'area-chart',
      Class: AreaChartVisualization,
      changeSubscription: null,
      instance: undefined
    },
    {
      id: 'scatterChart',
      name: 'Scatter Chart',
      icon: 'dot-chart',
      Class: ScatterChartVisualization,
      changeSubscription: null,
      instance: undefined
    }
  ];

  constructor(
    public injector: Injector,
    private host: ElementRef<HTMLElement>,
    private notebookService: NotebookService,
    private viewContainerRef: ViewContainerRef,
    private cdr: ChangeDetectorRef,
    private runtimeCompilerService: RuntimeCompilerService,
    private sanitizer: DomSanitizer,
    private ngZService: NgZService
  ) {}

  ngOnInit() {
    this.ngZService
      .contextChanged()
      .pipe(takeUntil(this.destroy$))
      .subscribe(change => {
        if (change.paragraphId === this.id) {
          this.cdr.markForCheck();
        }
      });
  }

  exportFile(type: 'csv' | 'tsv'): void {
    if (this.tableData && this.tableData.rows) {
      const wb = utils.book_new();
      const { columns, rows } = this.tableData;
      const columnKeys = getTableColumnKeys(this.tableData);
      const ws =
        rows.length > 0
          ? utils.aoa_to_sheet([columns, ...rows.map(row => columnKeys.map(key => row[key]))])
          : utils.aoa_to_sheet([]);
      utils.book_append_sheet(wb, ws, 'Sheet1');
      writeFile(wb, `export.${type}`, {
        bookType: 'csv',
        FS: type === 'tsv' ? '\t' : ','
      } as WritingOptions);
    }
  }

  copyToClipboard(type: 'tsv' | 'csv'): void {
    if (!this.tableData || !this.tableData.rows) {
      return;
    }
    const delimiter = type === 'tsv' ? '\t' : ',';
    const { columns, rows } = this.tableData;
    const columnKeys = getTableColumnKeys(this.tableData);
    const escape = (value: unknown): string => {
      const str = String(value ?? '');
      return str.includes(delimiter) || str.includes('"') || str.includes('\n') ? `"${str.replace(/"/g, '""')}"` : str;
    };
    const lines = [
      columns.map(escape).join(delimiter),
      ...rows.map(row => columnKeys.map(key => escape(row[key])).join(delimiter))
    ];
    const text = lines.join('\n');
    // TODO: Refactor the duplicated copy-to-clipboard logics
    const fallbackCopy = () => {
      const el = document.createElement('textarea');
      el.value = text;
      el.style.position = 'absolute';
      el.style.left = '-9999px';
      document.body.appendChild(el);
      el.select();
      document.execCommand('copy');
      document.body.removeChild(el);
    };
    // navigator.clipboard is undefined in non-secure contexts (e.g. plain HTTP),
    // where writeText would throw synchronously before the catch could run.
    if (navigator.clipboard) {
      navigator.clipboard.writeText(text).catch(fallbackCopy);
    } else {
      fallbackCopy();
    }
  }

  switchMode(mode: VisualizationMode) {
    if (!this.config) {
      throw new Error('config is not defined');
    }
    this.config.graph.mode = mode;
    this.renderGraph();
    this.configChange.emit(this.config);
  }

  switchSetting() {
    if (!this.config) {
      throw new Error('config is not defined');
    }
    this.config.graph.optionOpen = !this.config.graph.optionOpen;
    this.renderGraph();
    this.configChange.emit(this.config);
  }

  dismissResultAlert(event: MouseEvent): void {
    const container = event.currentTarget;
    const target = event.target;
    if (!(container instanceof Element) || !(target instanceof Element)) {
      return;
    }
    const button = target.closest('button.close[data-dismiss="alert"]');
    const alert = button?.parentElement;
    // ResultMessages warnings are dismissed locally, without changing the saved output.
    if (alert?.classList.contains('result-alert') && alert !== container && container.contains(alert)) {
      alert.remove();
    }
  }

  updateResult(config: ParagraphConfigResult, result: ParagraphIResultsMsgItem) {
    this.config = config;
    this.result = result;
    this.renderDefaultDisplay();
  }

  renderDefaultDisplay() {
    this.frontEndError = '';
    if (this.result.type === DatasetType.SVG || this.result.type === DatasetType.NULL) {
      this.outputResetVersion++;
      this.angularComponent = null;
      this.destroyVisualizations();
      if (this.portalOutlet?.hasAttached()) {
        this.portalOutlet.detach();
      }
    }
    switch (this.result.type) {
      case DatasetType.TABLE:
        this.renderGraph();
        break;
      case DatasetType.TEXT:
        this.renderText();
        break;
      case DatasetType.HTML:
        this.renderHTML();
        break;
      case DatasetType.IMG:
        this.renderImg();
        break;
      case DatasetType.SVG:
        this.renderSvg();
        break;
      case DatasetType.ANGULAR:
        this.renderAngular();
        break;
      case DatasetType.NULL:
        break;
      case DatasetType.NETWORK:
        // NULL has no display; NETWORK has no renderer in the Angular UI.
        break;
      default: {
        const _unhandled: never = this.result.type;
        break;
      }
    }
    this.cdr.detectChanges();
  }

  renderHTML(): void {
    const div = document.createElement('div');
    div.innerHTML = this.result.data;
    const codeEle = div.querySelector<HTMLElement>('pre code');
    if (codeEle) {
      hljs.highlightBlock(codeEle);
    }
    this.innerHTML = this.sanitizer.bypassSecurityTrustHtml(div.innerHTML);
  }

  renderAngular(): void {
    const resetVersion = this.outputResetVersion;
    this.runtimeCompilerService
      .createAndCompileTemplate(this.id, this.result.data)
      .then(data => {
        if (resetVersion !== this.outputResetVersion) {
          return;
        }
        this.angularComponent = data;
        this.cdr.markForCheck();
      })
      .catch(error => {
        if (resetVersion !== this.outputResetVersion) {
          return;
        }
        this.angularComponent = null;
        this.frontEndError = error.message;
        this.cdr.markForCheck();
      });
  }

  private checkAndReplaceCarriageReturn(data: string): string {
    const str = data.replace(/\r\n/g, '\n');
    if (/\r/.test(str)) {
      const generatedLines = str.split('\n').map(line => {
        if (!/\r/.test(line)) {
          return line;
        }
        const parts = line.split('\r');
        let currentLine = parts[0];
        for (let i = 1; i < parts.length; i++) {
          const part = parts[i];
          const partLength = part.length;
          // apply terminal-like output. carriage return has the effect of moving output cursor to the front.
          const overwritten = part + currentLine.substring(partLength);
          currentLine = overwritten;
        }
        return currentLine;
      });
      return generatedLines.join('\n');
    } else {
      return str;
    }
  }

  renderText(): void {
    const ansiUp = new AnsiUp();
    const processedData = this.checkAndReplaceCarriageReturn(this.result.data);
    this.plainText = this.sanitizer.bypassSecurityTrustHtml(ansiUp.ansi_to_html(processedData));
  }

  renderImg(): void {
    this.imgData = this.sanitizer.bypassSecurityTrustUrl(`data:image/png;base64,${this.result.data}`);
  }

  renderSvg(): void {
    this.imgData = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(this.result.data)}`;
  }

  setGraphConfig() {
    if (this.config?.graph) {
      this.getCurrentVisualization().instance?.setConfig(this.getDisplayGraphConfig());
    }
  }

  getCurrentVisualization(): VisualizationItem {
    return this.visualizations.find(v => v.id === this.config?.graph.mode) ?? this.visualizations[0];
  }

  private getDisplayGraphConfig(): GraphConfig {
    const graph = this.config!.graph;
    const mode = this.getCurrentVisualization().id;
    return mode === graph.mode ? graph : { ...graph, mode };
  }

  renderGraph() {
    this.setDefaultConfig();
    const visualizationItem = this.getCurrentVisualization();
    const graph = this.getDisplayGraphConfig();
    this.frontEndError =
      graph.mode !== this.config!.graph.mode
        ? `Visualization "${this.config!.graph.mode}" is unavailable. Showing table data.`
        : '';
    this.destroyVisualizations(visualizationItem.id);
    this.tableData.loadParagraphResult(this.result);

    if (!visualizationItem.instance) {
      const instance = new visualizationItem.Class(this.portalOutlet, this.viewContainerRef, graph);
      visualizationItem.instance = instance;
      visualizationItem.changeSubscription = instance.configChanged().subscribe(c => {
        this.config!.graph = c;
        this.renderGraph();
        this.configChange.emit({ graph: c });
      });
    } else {
      visualizationItem.instance.setConfig(graph);
    }

    const transformation = visualizationItem.instance.getTransformation();
    transformation.setConfig(graph);
    transformation.setTableData(this.tableData);
    visualizationItem.instance.render(transformation.transform(this.tableData));
  }

  destroyVisualizations(omit?: string) {
    this.visualizations.forEach(v => {
      if (v.id !== omit && v.instance) {
        v.changeSubscription?.unsubscribe();
        v.changeSubscription = null;
        v.instance.destroy();
        v.instance = undefined;
      }
    });
  }

  setDefaultConfig() {
    if (!this.config || !this.config.graph) {
      this.config = { graph: new GraphConfig() };
    }
    if (!this.config.graph.setting) {
      this.config.graph.setting = {};
    }
    if (
      !(this.config.graph.mode in this.config.graph.setting) ||
      !this.config.graph.setting[this.config.graph.mode as keyof GraphConfig['setting']]
    ) {
      switch (this.config.graph.mode) {
        case 'multiBarChart':
          this.config.graph.setting[this.config.graph.mode] = new VisualizationMultiBarChart();
          break;
        case 'stackedAreaChart':
          this.config.graph.setting[this.config.graph.mode] = new VisualizationStackedAreaChart();
          break;
        case 'lineChart':
          this.config.graph.setting[this.config.graph.mode] = new VisualizationLineChart();
          break;
        case 'scatterChart':
          this.config.graph.setting[this.config.graph.mode] = new VisualizationScatterChart();
          break;
        default:
          break;
      }
    }
  }

  onResize($event: NzResizeEvent) {
    if (!this.config) {
      throw new Error('config is not defined');
    }
    const config = this.config;
    const { width, height, col } = $event;
    if (height === undefined) {
      throw new Error('height is not defined');
    }
    if (this.result.type === DatasetType.TABLE) {
      config.graph.height = height;
      this.setGraphConfig();
    }
    this.sizeChange.emit({ width, height, col });
  }

  private readonly authorizeTerminal = (event: MessageEvent<TerminalAuthorizationRequest | null>): void => {
    const request = event.data;
    if (
      request?.type !== 'ZEPPELIN_TERMINAL_AUTH_REQUEST' ||
      !this.noteId ||
      request.noteId !== this.noteId ||
      request.paragraphId !== this.id ||
      typeof request.challenge !== 'string' ||
      !/^[A-Za-z0-9_-]{43}$/.test(request.challenge)
    ) {
      return;
    }
    const host = this.host.nativeElement;
    const iframe = Array.from(host.querySelectorAll<HTMLIFrameElement>('iframe[data-zeppelin-terminal="true"]')).find(
      candidate => candidate.contentWindow === event.source
    );
    const frame = iframe?.contentWindow;
    if (!iframe || !frame) {
      return;
    }
    const src = iframe.src;
    let url: URL;
    try {
      url = new URL(src, document.baseURI);
    } catch {
      return;
    }
    const fragment = new URLSearchParams(url.hash.slice(1));
    if (
      url.origin !== event.origin ||
      fragment.get('noteId') !== this.noteId ||
      fragment.get('paragraphId') !== this.id ||
      fragment.get('challenge') !== request.challenge
    ) {
      return;
    }
    this.notebookService
      .createTerminalAuthorizationProof(this.noteId, this.id, request.challenge)
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: proof => {
          if (host.contains(iframe) && iframe.contentWindow === frame && iframe.src === src) {
            frame.postMessage(
              {
                type: 'ZEPPELIN_TERMINAL_AUTH_RESPONSE',
                noteId: request.noteId,
                paragraphId: request.paragraphId,
                challenge: request.challenge,
                proof
              },
              event.origin
            );
          }
        },
        error: () => {}
      });
  };

  ngAfterViewInit(): void {
    window.addEventListener('message', this.authorizeTerminal);
    this.renderDefaultDisplay();
  }

  ngOnDestroy(): void {
    window.removeEventListener('message', this.authorizeTerminal);
    this.destroyVisualizations();
    this.destroy$.next();
    this.destroy$.complete();
  }
}
