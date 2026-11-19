import { createRoot } from 'react-dom/client';
import App from './App';
import OperatorPanelApp from './operator/OperatorPanelApp';
import './styles.css';

const operatorPanel = globalThis.location.pathname.replace(/\/+$/, '') === '/painel';
if (operatorPanel) {
  document.title = 'Urba · Painel da arquiteta';
}

createRoot(document.getElementById('root')!).render(
  operatorPanel ? <OperatorPanelApp /> : <App />,
);
