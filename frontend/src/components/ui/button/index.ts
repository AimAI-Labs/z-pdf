import { cva, type VariantProps } from "class-variance-authority";

export { default as Button } from "./Button.vue";

export const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap font-normal tracking-[-0.012em] transition-[color,background-color,border-color,transform] duration-150 ease-out select-none focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-45 active:scale-[0.96] motion-reduce:active:scale-100 [&_svg]:pointer-events-none [&_svg]:size-3.5 [&_svg]:shrink-0",
  {
    variants: {
      variant: {
        default:
          "rounded-full bg-primary text-primary-foreground hover:bg-primary-focus active:bg-primary",
        "secondary-pill":
          "rounded-full border border-primary bg-transparent text-primary hover:bg-primary/[0.06] active:bg-primary/[0.1]",
        dark: "rounded-sm border border-white/14 bg-apple-nav-surface text-white hover:bg-white/16 active:bg-white/20",
        secondary:
          "rounded-sm border border-apple-divider-soft bg-secondary text-secondary-foreground hover:bg-accent hover:text-foreground",
        outline:
          "rounded-sm border border-input bg-card text-foreground hover:bg-muted hover:border-foreground/25",
        ghost: "rounded-sm text-foreground/80 hover:bg-accent hover:text-foreground",
        destructive:
          "rounded-full bg-destructive text-destructive-foreground hover:bg-destructive/90",
      },
      size: {
        default: "min-h-9 px-4 py-1.5 text-[14px]",
        lg: "min-h-10.5 px-6 py-2.5 text-[15px]",
        sm: "min-h-8 px-3 py-1 text-[13px]",
        xs: "min-h-6.5 px-2.5 py-0.5 text-[12px]",
        icon: "size-8 rounded-full p-0",
      },
    },
    defaultVariants: {
      variant: "outline",
      size: "default",
    },
  },
);

export type ButtonVariants = VariantProps<typeof buttonVariants>;
