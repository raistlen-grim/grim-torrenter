import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/**
 * The plain skull mark, for small sizes (header, login). The larger skull-with-scythe version is
 * a static file, public/mark-scythe.svg. Drawn inline so it takes the theme's --mark colour;
 * the cut-outs (eyes, nose, teeth) are painted in `cutout`, which should be the colour of
 * whatever the mark sits on. See design_docs/0108 and 0109.
 */
@Component({
  selector: 'app-mark',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { class: 'inline-flex shrink-0' },
  template: `
    <svg
      aria-hidden="true"
      viewBox="7 6 30 31"
      [attr.width]="size()"
      [attr.height]="size()"
    >
      <path
        d="M22 8C14 8 9 13.5 9 20.5c0 4 1.8 7 4.5 9V33a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-3.5c2.7-2 4.5-5 4.5-9C35 13.5 30 8 22 8z"
        fill="var(--mark)"
      />
      <circle cx="17" cy="21" r="3.3" [attr.fill]="cutout()" />
      <circle cx="27" cy="21" r="3.3" [attr.fill]="cutout()" />
      <path d="M22 25.2l-1.7 3.2h3.4z" [attr.fill]="cutout()" />
      <path
        d="M19 31.5V35M22 31.5V35M25 31.5V35"
        [attr.stroke]="cutout()"
        stroke-width="1.4"
        fill="none"
      />
    </svg>
  `,
})
export class Mark {
  /** Width and height in CSS pixels. */
  readonly size = input(24);
  /** Colour of the eyes, nose and teeth - the surface behind the mark. */
  readonly cutout = input('var(--card)');
}
