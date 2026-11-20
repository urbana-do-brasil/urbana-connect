import { createRoot } from 'react-dom/client';
import App from './App';
import ArchitectReviewApp from './architect/ArchitectReviewApp';
import OperatorPanelApp from './operator/OperatorPanelApp';
import './styles.css';

const pathname = globalThis.location.pathname.replace(/\/+$/, '');
const reviewPanel = pathname === '/painel/revisao';
const operatorPanel = pathname === '/painel';
if (reviewPanel) {
  document.title = 'Urba · Revisão de briefings';
}
if (operatorPanel) {
  document.title = 'Urba · Painel da arquiteta';
}

createRoot(document.getElementById('root')!).render(
  reviewPanel ? <ArchitectReviewApp /> : operatorPanel ? <OperatorPanelApp /> : <App />,
);
