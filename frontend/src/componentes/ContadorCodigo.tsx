import { useEffect, useState } from 'react';
import { desfaseDelEquipo, segundosParaElSiguiente } from '../auth/codigosUsados';

/**
 * Cuenta atras hasta el proximo codigo TOTP.
 *
 * Los codigos cambian en los multiplos de 30 s del reloj universal, iguales para todos los
 * dispositivos, asi que el momento del cambio se calcula sin conocer ningun secreto. Verlo
 * evita el error mas comun: teclear un numero que esta a punto de caducar. La hora es la del
 * servidor, corregida con el desfase del equipo (ver `ajustarReloj`).
 */
export function ContadorCodigo({ avisoDeReuso }: { avisoDeReuso?: boolean }) {
  const [segundos, setSegundos] = useState(segundosParaElSiguiente);

  useEffect(() => {
    const temporizador = setInterval(() => setSegundos(segundosParaElSiguiente()), 1000);
    return () => clearInterval(temporizador);
  }, []);

  if (avisoDeReuso) {
    return (
      <p className="texto-ayuda aviso-reuso" role="status">
        Ese código ya se usó. El siguiente aparece en <strong>{segundos} s</strong>.
      </p>
    );
  }

  const desfase = desfaseDelEquipo();
  return (
    <p className="texto-ayuda" role="status">
      Su código cambia en <strong>{segundos} s</strong>.
      {Math.abs(desfase) >= 3 && (
        <>
          {' '}
          El reloj de este equipo va {Math.abs(desfase)} s {desfase < 0 ? 'atrasado' : 'adelantado'}; el contador ya lo
          corrige.
        </>
      )}
    </p>
  );
}
