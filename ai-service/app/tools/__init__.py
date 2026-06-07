from app.tools.current_time import get_current_time
from app.tools.request_create_ticket import create_ticket
from app.tools.search_tickets import search_tickets
from app.tools.web_search import web_search
from app.config import config

AGENT_TOOLS = [get_current_time, search_tickets, create_ticket]

if config.WEB_SEARCH_ENABLED:
    AGENT_TOOLS.append(web_search)
