import { definePreset } from '@primeuix/themes';
import Aura from '@primeuix/themes/aura';

/**
 * Aura with a quieter canvas, indigo accent, and larger radii.
 * Component behavior stays on the PrimeNG defaults.
 */
export const NabehTheme = definePreset(Aura, {
  primitive: {
    borderRadius: {
      sm: '8px',
      md: '10px',
      lg: '14px',
      xl: '18px'
    }
  },
  semantic: {
    primary: {
      50: '{indigo.50}',
      100: '{indigo.100}',
      200: '{indigo.200}',
      300: '{indigo.300}',
      400: '{indigo.400}',
      500: '{indigo.500}',
      600: '{indigo.600}',
      700: '{indigo.700}',
      800: '{indigo.800}',
      900: '{indigo.900}',
      950: '{indigo.950}'
    },
    focusRing: {
      width: '2px',
      style: 'solid',
      offset: '2px',
      shadow: 'none'
    },
    formField: {
      borderRadius: '{border.radius.md}',
      paddingX: '0.75rem',
      paddingY: '0.5rem',
      shadow: 'none'
    },
    overlay: {
      modal: {
        borderRadius: '20px',
        shadow: '0 24px 48px -12px rgb(15 23 42 / 28%)'
      },
      popover: {
        borderRadius: '{border.radius.lg}',
        shadow: '0 16px 40px -12px rgb(15 23 42 / 22%)'
      }
    },
    mask: {
      background: 'light-dark(rgb(15 23 42 / 32%), rgb(0 0 0 / 55%))'
    },
    surface: {
      50: 'light-dark(#f4f6fb, #0c0e14)'
    }
  }
});
