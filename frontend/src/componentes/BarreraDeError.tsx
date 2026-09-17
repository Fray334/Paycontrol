import { Component } from 'react';
import type { ErrorInfo, ReactNode } from 'react';

/**
 * Contiene un fallo de renderizado dentro de la seccion donde ocurre.
 *
 * Sin esto, React desmonta la aplicacion entera ante cualquier excepcion: el usuario ve una
 * pagina en blanco, sin barra superior ni forma de volver, y el unico rastro esta en la
 * consola del navegador. Un error al pintar una tabla no debe costar la sesion.
 *
 * No sustituye al manejo de errores de cada pantalla; es la ultima red, para lo que nadie
 * previo.
 */
interface Props {
  children: ReactNode;
  /** Se invoca para ofrecer una salida cuando la seccion no puede pintarse. */
  alVolver?: () => void;
}

interface Estado {
  error: Error | null;
}

export class BarreraDeError extends Component<Props, Estado> {
  state: Estado = { error: null };

  static getDerivedStateFromError(error: Error): Estado {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('[pantalla]', error, info.componentStack);
  }

  render() {
    const { error } = this.state;
    if (!error) {
      return this.props.children;
    }

    return (
      <div className="tarjeta tarjeta-fallo">
        <h2>Esta sección no se pudo mostrar</h2>
        <p className="texto-ayuda">
          El problema está en la aplicación, no en sus datos: nada de lo que hizo se ha
          perdido. Puede volver e intentarlo de nuevo.
        </p>

        {import.meta.env.DEV && <pre className="aviso-detalle">{error.message}</pre>}

        <div className="acciones">
          {this.props.alVolver && (
            <button
              type="button"
              className="boton boton-primario"
              onClick={() => {
                this.setState({ error: null });
                // Sin llamada opcional: el ofuscador de produccion la convierte en una llamada
                // incondicional. Hoy el boton solo se pinta si `alVolver` existe, pero de esa
                // forma el fallo no depende de que esa guarda siga estando.
                if (this.props.alVolver) this.props.alVolver();
              }}
            >
              Volver
            </button>
          )}
          <button
            type="button"
            className="boton boton-secundario"
            onClick={() => this.setState({ error: null })}
          >
            Reintentar
          </button>
        </div>
      </div>
    );
  }
}
